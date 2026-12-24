package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.StillDoneCapability;
import com.walpro.autobuilder.client.LlmCallContext;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityType;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.kernel.domain.capability.VerificationProcedure;
import com.walpro.autobuilder.port.Message;
import com.walpro.autobuilder.port.ModelPort;
import com.walpro.autobuilder.util.ClassDigest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Autobuilder's own reading of whether a removed type's behaviour is still there: the type as it was beside the code now. */
@Component
@RequiredArgsConstructor
public class BuiltInStillDone implements StillDoneCapability {

    private static final String STILL_DONE_SYSTEM = "You check whether a software project still does what one of its"
            + " types did, after a change removed that type. Answer only in the format asked for.";
    private static final Pattern DONE_VERDICT = Pattern.compile("(?m)^\\s*VERDICT:\\s*(DONE|GONE)\\b");
    private static final Pattern WHERE = Pattern.compile("(?m)^\\s*WHERE:\\s*(\\S+)\\s*$");
    /** Characters of the project's code shown with the question; a code base beyond it is shown in part, and says so. */
    static final int STILL_DONE_CODE_CHARS = 60_000;

    private static final Pattern REASON = Pattern.compile("(?m)^\\s*REASON:\\s*(.+?)\\s*$");

    private final ModelPort llmClient;

    @Override
    public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("autobuilder", "still-done"),
                new CapabilityVersion(ClassDigest.shortOf(BuiltInStillDone.class))), "Autobuilder's reading of whether a removed type's work is still done",
                Set.of(new CapabilityType("autobuilder", "still-done", 1)), Set.of(), Set.of(CONTRACT), Set.of(),
                Optional.of(VerificationProcedure.CONTRACT_TEST));
    }

    @Override
    public Duration longestInvocation() {
        return llmClient.longestAsk();
    }

    @Override
    public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
        try {
            return new CapabilityResult.Success<>(judge(request), List.of(), Map.of());
        } catch (RuntimeException e) {
            return new CapabilityResult.Failure<>("MODEL_CALL_FAILED", String.valueOf(e.getMessage()), true);
        }
    }

    private Answer judge(Request q) {
        StringBuilder shown = new StringBuilder();
        int omitted = 0;
        for (Map.Entry<String, String> e : q.code().entrySet()) {
            String block = "--- " + e.getKey() + " ---\n" + e.getValue() + "\n";
            if (shown.length() + block.length() > STILL_DONE_CODE_CHARS) { omitted++; continue; }
            shown.append(block);
        }
        String answer = ask(STILL_DONE_SYSTEM, null, "A project was brought into this one with this intent -- what the person"
                + " asked to take from it:\n" + (q.intent() == null || q.intent().isBlank() ? "(not recorded)" : q.intent())
                + "\n\nThe intent was read as asking the project to use the type " + q.type() + ". The type is no longer in"
                + " the project.\n\n" + q.type() + " AS IT WAS:\n" + q.original() + "\n\nTHE PROJECT'S CODE NOW:\n" + shown
                + (omitted == 0 ? "" : "(" + omitted + " more file(s) not shown for space.)\n")
                + "\nDoes the project still do what the intent asks of " + q.type() + " -- the behaviour a user of the"
                + " project sees, wherever its code now lives -- and is that code reached when the project runs?"
                + " Judge the behaviour, not how the code is written: the same behaviour written differently is done."
                + " DONE when it is; name the one file that does it. GONE when the behaviour is missing, or present but"
                + " never reached."
                + "\n\nVERDICT: DONE or GONE\nWHERE: <the file's path as shown above, or NONE>\nREASON: one sentence");
        Matcher v = DONE_VERDICT.matcher(answer);
        if (!v.find()) return new Unusable("the reply holds no verdict", answer);
        boolean done = v.group(1).equals("DONE");
        Matcher w = WHERE.matcher(answer);
        String where = w.find() && !w.group(1).equalsIgnoreCase("NONE") ? w.group(1) : null;
        Matcher r = REASON.matcher(answer);
        return new Judged(done, done ? where : null, r.find() ? r.group(1) : "");
    }

    /** The model's words, empty when it gives none; a call that fails throws. */
    private String ask(String system, String effort, String user) {
        try (var purpose = LlmCallContext.scopeIfUnscoped("project-input")) {
            var r = llmClient.ask(List.of(new Message("system", system), new Message("user", user)), effort);
            return r == null || r.getBody() == null || r.getBody().getFirstContent() == null ? "" : r.getBody().getFirstContent();
        }
    }
}
