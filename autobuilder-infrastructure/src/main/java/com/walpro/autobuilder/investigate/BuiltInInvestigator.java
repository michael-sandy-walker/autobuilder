package com.walpro.autobuilder.investigate;

import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.InvestigationCapability;
import com.walpro.autobuilder.client.LlmCallContext;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityType;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.kernel.domain.capability.VerificationProcedure;
import com.walpro.autobuilder.port.ChatResponse;
import com.walpro.autobuilder.port.Message;
import com.walpro.autobuilder.port.ModelPort;
import com.walpro.autobuilder.util.ClassDigest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * T4-EE: Autobuilder's own investigator: a model that sees neither the logs nor the project whole. It looks with one probe
 * at a time ({@link FileSearch}), sees the result, and chooses the next until it can answer or its probes run out. Slice D:
 * a log holds copies of files as they were when logged, so what a file contains NOW is read from the project
 * (field141 answered "the current content" with a copy two merges old).
 *
 * <p>Finding the way into a log (which markers delimit a cycle, how a failure is printed) is the model's work.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BuiltInInvestigator implements InvestigationCapability {

    /** The most model asks an investigation with {@code probes} probes and no objections makes: each probe and the answer. */
    public static int mostAsks(int probes) {
        return probes + 1;
    }

    private static final String LOG_PROBES = """
            #Probe search <log> <regex>
              the log lines matching the regex (Java syntax, case-insensitive), with their line numbers: the \
            first %d and how many there are in all
            #Probe read <log> <first line> <last line>
              those log lines, at most %d at a time
            #Probe count <log> <regex>
              how many log lines match
            """.formatted(FileSearch.MAX_MATCHES, FileSearch.MAX_READ_LINES);

    private static final String TREE_PROBES = """
            #Probe files <regex>
              the project's file paths matching the regex, at most %d
            #Probe find <regex>
              the lines of the project's files, as they are NOW, matching the regex: path, line number and \
            text, the first %d and how many there are in all
            #Probe open <path> <first line> <last line>
              those lines of a project file as it is NOW, at most %d at a time
            """.formatted(ProjectTree.MAX_FILES_LISTED, FileSearch.MAX_MATCHES, FileSearch.MAX_READ_LINES);

    /**
     * T4-EI: the instructions when there are no logs, only a project's files -- another project's source, read to find
     * out what it can do or how it does something.
     */
    static String treeOnlySystem() {
        return "You answer a question about a software project by reading its FILES. They are not shown to you whole: " +
                "you look with probes, one probe per reply, and you see its result before you choose the next one.\n\n" +
                "Reply with exactly ONE of these, nothing else:\n\n" +
                TREE_PROBES + "\n" +
                "#Answer\n<the answer, in the form the question asks for>\n\n" +
                "Answer only from what your probes showed. If they did not show it, say so.";
    }

    /** The instructions for the sources this investigation has: the run's logs, and the project now when given. */
    static String system(boolean withTree) {
        String sources = withTree
                ? "You answer a question about a software run from two sources: the run's LOGS, which record what " +
                  "happened in order, and the PROJECT'S FILES AS THEY ARE NOW. A copy of a file inside a log is that " +
                  "file as it was when it was logged and may have changed since; for what a file contains now, read " +
                  "the project's file, and for what happened, read the logs."
                : "You answer a question about a software run by reading its logs.";
        return sources + " Neither is shown to you whole: you look with probes, one probe per reply, and you see " +
                "its result before you choose the next one.\n\n" +
                "Reply with exactly ONE of these, nothing else:\n\n" +
                LOG_PROBES + (withTree ? TREE_PROBES : "") + "\n" +
                "#Answer\n<the answer, citing the log lines or file lines it rests on>\n\n" +
                "Answer only from what your probes showed. If they did not show it, say so.";
    }

    private static final Pattern PROBE = Pattern.compile("#Probe\\s+(\\w+)\\s+(.+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ANSWER = Pattern.compile("#Answer\\s*(.*)", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    /** {@code path:first-last} or {@code path:line}; a path has a file extension, so prose with a colon is not one. */
    private static final Pattern PLACE = Pattern.compile("([\\w./$-]+\\.[A-Za-z]\\w*):(\\d+)(?:\\s*-\\s*(\\d+))?");
    private static final String NO_PROBES_LEFT = "No probes left. Reply with #Answer from what your probes showed.";

    private final ModelPort llmClient;

    @Override
    public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("autobuilder", "investigation"),
                new CapabilityVersion(ClassDigest.shortOf(BuiltInInvestigator.class))), "Autobuilder's search of logs and files",
                Set.of(new CapabilityType("autobuilder", "investigation", 1)), Set.of(), Set.of(CONTRACT), Set.of(),
                Optional.of(VerificationProcedure.CONTRACT_TEST));
    }

    @Override
    public Duration longestInvocation() {
        return llmClient.longestAsk().multipliedBy(mostAsks(LogInvestigator.DEFAULT_PROBES));
    }

    @Override
    public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
        Path folder = request.project() == null ? null : Path.of(request.project());
        ProjectTree tree = folder == null || !Files.isDirectory(folder) ? null : new ProjectTree(folder);
        try (var scope = LlmCallContext.scope("log-investigator", request.cycle())) {
            return new CapabilityResult.Success<>(new Conversation(request, tree).toItsAnswer(), List.of(), Map.of());
        }
    }

    /** One question's exchange with the model, begun afresh or taken up where an answer was objected to. */
    private final class Conversation {
        private final Map<String, List<String>> logs;
        private final ProjectTree tree;
        private final List<Message> messages = new ArrayList<>();
        private final List<Probe> probes = new ArrayList<>();
        private final String read;
        private int left;

        private Conversation(Request request, ProjectTree tree) {
            this.logs = request.logs();
            this.tree = tree;
            if (request.objection() == null) {
                left = request.probes();
                read = source(logs, tree);
                say("system", logs.isEmpty() && tree != null ? treeOnlySystem() : system(tree != null));
                say("user", opening(request.question(), logs, tree, left));
                return;
            }
            var earlier = request.objection().earlier().work();
            String objection = request.objection().text();
            left = earlier.probesLeft();
            read = earlier.read();
            for (String said : earlier.transcript()) {
                int role = said.indexOf('\n');
                say(said.substring(0, role), said.substring(role + 1));
            }
            probes.addAll(earlier.probes());
            probes.add(new Probe("(answer not accepted)", objection));
            boolean afterTheLast = messages.get(messages.size() - 2).getContent().startsWith("No probes left.")
                    || messages.get(messages.size() - 2).getContent().endsWith("No probes left. Reply with a corrected #Answer.");
            say("user", objection + (afterTheLast ? "\n\nNo probes left. Reply with a corrected #Answer."
                    : "\n\n(" + left + " probes left; probe again or reply with a corrected #Answer)"));
            if (afterTheLast) left = LAST_ASKED;
        }

        private void say(String role, String text) {
            messages.add(new Message(role, text));
        }

        private Answer toItsAnswer() {
            while (left > 0) {
                left--;
                String reply = ask(messages);
                if (reply == null) return unanswered();
                say("assistant", reply);
                Matcher answer = ANSWER.matcher(reply);
                Matcher probe = PROBE.matcher(reply);
                boolean probed = probe.find();
                if (answer.find() && !probed) return answered(answer.group(1).strip());
                String asked;
                String result;
                if (probed) {
                    asked = probe.group(0).strip();
                    result = FileSearch.run(probe.group(1).toLowerCase(), probe.group(2).strip(), logs, tree);
                } else {
                    asked = "(no probe)";
                    result = "That was neither a #Probe line nor an #Answer. Reply with exactly one of them.";
                }
                probes.add(new Probe(asked, result));
                say("user", result + "\n\n(" + left + " probes left)");
            }
            if (left != LAST_ASKED) say("user", NO_PROBES_LEFT);
            left = 0;
            String last = ask(messages);
            Matcher answer = last == null ? null : ANSWER.matcher(last);
            if (answer == null || !answer.find()) return unanswered();
            say("assistant", last);
            return answered(answer.group(1).strip());
        }

        private Answer answered(String text) {
            return new Answered(text, placesIn(text), work());
        }

        private Answer unanswered() {
            return new Unanswered("the model gave no answer", work());
        }

        private Work work() {
            return new Work(probes, read, left, messages.stream().map(m -> m.getRole() + "\n" + m.getContent()).toList());
        }
    }

    private static final int LAST_ASKED = -1;

    /** The places {@code answer} names, in its order. */
    static List<Place> placesIn(String answer) {
        List<Place> out = new ArrayList<>();
        Matcher m = PLACE.matcher(answer == null ? "" : answer);
        while (m.find()) {
            String path = m.group(1).replace('\\', '/');
            while (path.startsWith("./")) path = path.substring(2);
            try {
                int first = Integer.parseInt(m.group(2));
                out.add(new Place(path, first, m.group(3) == null ? first : Integer.parseInt(m.group(3))));
            } catch (NumberFormatException e) {
                // not a line number: no place
            }
        }
        return out;
    }

    /** T4-MK: what an investigation reads, named so an answer can say where it came from. */
    static String source(Map<String, List<String>> logs, ProjectTree tree) {
        List<String> parts = new ArrayList<>();
        if (tree != null) parts.add("the project's files as they are now (" + tree.files().size() + " files, digest "
                + tree.digest() + ")");
        logs.forEach((name, lines) -> parts.add(name + " (" + lines.size() + " lines)"));
        return parts.isEmpty() ? null : String.join("; ", parts);
    }

    private String ask(List<Message> conversation) {
        try {
            ResponseEntity<ChatResponse> response = llmClient.ask(List.copyOf(conversation));
            return response == null || response.getBody() == null ? null : response.getBody().getFirstContent();
        } catch (RuntimeException e) {
            log.info("T4-EE: log investigation stopped, the model did not answer -- {}", e.getMessage());
            return null;
        }
    }

    static String opening(String question, Map<String, List<String>> logs, ProjectTree tree, int probes) {
        StringBuilder sb = new StringBuilder("QUESTION:\n").append(question).append("\n");
        if (!logs.isEmpty()) sb.append("\nTHE LOGS:\n");
        logs.forEach((name, lines) -> sb.append("  ").append(name).append(" -- ").append(lines.size()).append(" lines\n"));
        if (tree != null) sb.append("\nTHE PROJECT NOW: ").append(tree.files().size()).append(" files\n");
        sb.append("\nYou have ").append(probes).append(" probes. Reply with your first #Probe.");
        return sb.toString();
    }
}
