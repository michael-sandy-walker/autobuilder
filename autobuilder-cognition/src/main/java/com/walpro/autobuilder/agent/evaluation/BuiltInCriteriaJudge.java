package com.walpro.autobuilder.agent.evaluation;

import com.walpro.autobuilder.capability.api.CriteriaJudgementCapability;
import com.walpro.autobuilder.capability.api.ExecutionContext;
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
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Autobuilder's own criteria judge: one model reading of the files, criterion by criterion -- in several prompts when
 * they do not fit its window, each criterion's files whole and the rest outlined.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BuiltInCriteriaJudge implements CriteriaJudgementCapability {

    static final int MAX_FILES = 25;

    /**
     * T2-FI: a budget for the whole FILES block, not a per-file line count.
     *
     * <p>The cap it replaces was {@code MAX_LINES_PER_FILE = 150}, and it manufactured a false
     * completion. Run {@code 2026-09-11_16-27-02} asked whether the tool prints the malformed row's
     * physical line; {@code Main.java} is 215 lines and {@code countPhysicalLines} — the method that
     * computes the number — is at 200, so the model saw the CALL SITE and never the body. It filled
     * the gap from the requirement text and answered met. Proven by ablation, same model, same
     * prompt, temperature 0, 5 samples each way: cropped it says {@code line 2} (the specification's
     * value), whole it says {@code line 1} (what the artifact really prints).
     *
     * <p><b>Why a character budget and why this default.</b> A per-file line cap crops the largest
     * file, which is the one a behavioural criterion is usually about, while leaving small files
     * whole — it spends the allowance in exactly the wrong order. The default is set against
     * measured facts rather than taste: the four targets' entire Java sources are 8.3k, 15.8k, 8.1k
     * and 7.3k characters, so this is roughly eight times the largest project the loop has ever
     * evolved, and about 30k tokens against the configured model's measured 262,144-token context.
     * Truncation should therefore be rare — which is what makes refusing to close on it safe rather
     * than a wall ([[feedback-relative-thresholds]]).
     */
    @Value("${autobuilder.verification.file-budget-chars:120000}")
    @Setter
    private int fileBudgetChars = 120_000;

    private static final Pattern ASSESSMENT_LINE =
            Pattern.compile("(?m)^\\s*(\\d+)\\.\\s*([✓✗])\\s*(.+)$");
    /** T6-T: "N. ? needs <path>[, <path>]" -- the criterion cannot be judged without a file that was only referenced. */
    private static final Pattern NEEDS_LINE = Pattern.compile("(?m)^\\s*(\\d+)\\.\\s*\\?\\s*needs?:?\\s+(.+)$");
    /** T6-T: "N. <path>, <path>" or "N. none" -- the locating pass's answer. */
    private static final Pattern LOCATE_LINE = Pattern.compile("(?m)^\\s*(\\d+)\\.\\s*(.+)$");
    /** T6-T: rounds of the decentralized verification -- the first, and the ones answering "? needs". */
    static final int MAX_ROUNDS = 3;

    /**
     * T6-T: the deployed context, so the file budget is a share of what the model can read rather than a constant
     * that outgrew it (120,000 characters against a 32k-token window: the 2026-10-06 closure prompt was 128,000).
     * Optional; absent, the configured budget stands.
     */
    @Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.client.PromptTokenBudget promptTokenBudget;

    /** The characters the files may take, after {@code otherChars} of prompt around them. */
    int fileBudget(int otherChars) {
        int budget = fileBudgetChars > 0 ? fileBudgetChars : Integer.MAX_VALUE;
        if (promptTokenBudget != null) {
            long fromContext = (long) promptTokenBudget.promptHeadroomTokens() * 4 - otherChars - SYSTEM_PROMPT.length();
            budget = (int) Math.max(0, Math.min(budget, fromContext));
        }
        return budget;
    }

    private static final String SYSTEM_PROMPT = """
            You verify whether acceptance criteria are satisfied by the current state of a codebase.
            Assess only what the shown files actually implement. Answer strictly in the requested format with no extra commentary.

            BEHAVIOURAL GRADING RULE: when a requirement names internal structure (a specific
            method, field, class, or helper name), grade the observable behaviour that requirement
            implies, NOT the literal identifier. The implementation may choose any internal shape that
            produces the behaviour. Example: "ServiceX.findItemsByOwner() correctly retrieves items"
            is satisfied by ANY code path that retrieves items for an owner, regardless of method name.
            Grade ✗ only when the behaviour itself is absent from the shown files.

            TEST RUN RULE: when a PROJECT TEST RUN section is present, it is an OBSERVATION of the
            project's own tests executing on exactly these files, not a claim. Judge any requirement
            about tests running or passing from it, never by predicting outcomes from the source.
            """;

    /** The most prompts one judgement sends; a criterion still open then is not judged. */
    static final int MAX_ASKS = 100;
    private static final String LEFT_OUT = "the reply left it out twice";

    private final ModelPort llmClient;

    @Override
    public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("autobuilder", "criteria-judgement"),
                new CapabilityVersion(ClassDigest.shortOf(BuiltInCriteriaJudge.class))), "Autobuilder's reading of criteria",
                Set.of(new CapabilityType("autobuilder", "criteria-judgement", 1)), Set.of(), Set.of(CONTRACT), Set.of(),
                Optional.of(VerificationProcedure.CONTRACT_TEST));
    }

    @Override
    public Duration longestInvocation() {
        return llmClient.longestAsk().multipliedBy(MAX_ASKS);
    }

    @Override
    public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
        String notes = request.observations().stream().map(Section::text)
                .reduce((before, next) -> before.strip() + "\n\n" + next).orElse("");
        return new CapabilityResult.Success<>(judge(request.subject(), request.criteria(), request.files(), notes, new Asks()),
                List.of(), Map.of());
    }

    private Answer judge(String subject, List<String> criteria, Map<String, String> files, String notes, Asks asks) {
        Evidence evidence = buildPrompt(subject, criteria, files, notes);
        if (!evidence.complete()) {
            // T6-T: the tree does not fit -- verify it in pieces that do, the rest referenced by outline.
            log.info("T6-T: the files do not fit one verification prompt ({}) -- verifying per criterion, the rest"
                    + " of the tree referenced", evidence.describeGaps());
            return judgeInPieces(subject, criteria, files, notes, asks);
        }
        String response = asks.ask(evidence.prompt());
        if (response == null) return new Unusable("no answer came back", null);
        Map<Integer, Boolean> passed = parse(response, criteria.size());
        if (passed.isEmpty()) {
            log.warn("T4-BP-1: unparseable verification response — no observation recorded");
            return new Unusable("the reply judges no criterion", response);
        }
        askForLeftOut(subject, criteria, files, notes, passed, asks);
        List<Verdict> verdicts = new ArrayList<>();
        for (int i = 1; i <= criteria.size(); i++) {
            Boolean met = passed.get(i);
            verdicts.add(met == null ? new NotJudged(LEFT_OUT) : met ? new Met("") : new NotMet(""));
        }
        return new Judged(verdicts);
    }

    /**
     * The criteria a reply left out, asked once more by themselves. Taken as not met, as they were, they became work on
     * code nobody had judged.
     */
    private void askForLeftOut(String subject, List<String> criteria, Map<String, String> files, String notes,
                               Map<Integer, Boolean> passed, Asks asks) {
        List<Integer> leftOut = new ArrayList<>();
        for (int i = 1; i <= criteria.size(); i++) if (!passed.containsKey(i)) leftOut.add(i);
        if (leftOut.isEmpty()) return;
        String response = asks.ask(buildPrompt(subject, leftOut.stream().map(i -> criteria.get(i - 1)).toList(), files, notes).prompt());
        Map<Integer, Boolean> second = response == null ? Map.of() : parse(response, leftOut.size());
        second.forEach((k, met) -> passed.put(leftOut.get(k - 1), met));
        log.info("T4-ME: the reply left out {} of {} criteria -- asked again, {} judged", leftOut.size(), criteria.size(),
                second.size());
    }

    /**
     * T6-T: verification of a tree too large for one prompt (the user's direction, 2026-10-06: "split it up and
     * process it in such a way that it can fit the context window while the other part of the tree gets only
     * referenced").
     *
     * <p>Each criterion has HOME files: the files whose class it names, those a locating pass over the outlines
     * points to when it names none, and those it asks for. Criteria are packed into calls whose home files fit
     * whole; every other file is shown only as its outline (path and declarations). A criterion is answered
     * ✓, ✗, or "? needs &lt;path&gt;", and a "needs" answer is asked again with that file whole, for at most
     * {@link #MAX_ROUNDS} rounds.
     *
     * <p>T2-FI's rule holds per call: a ✓ counts only from a call that showed its files whole; a ✗ counts from
     * any call (the asymmetry: a wrong block costs cycles, a wrong pass a false completion). A criterion
     * a reply leaves out is asked once more.
     */
    private Answer judgeInPieces(String subject, List<String> features, Map<String, String> files,
                                           String structuralNotes, Asks asks) {
        Map<Integer, java.util.LinkedHashSet<String>> home = new LinkedHashMap<>();
        List<Integer> unhomed = new ArrayList<>();
        for (int i = 1; i <= features.size(); i++) {
            java.util.LinkedHashSet<String> named = namedFiles(features.get(i - 1), files);
            home.put(i, named);
            if (named.isEmpty()) unhomed.add(i);
        }
        if (!unhomed.isEmpty()) locate(subject, features, unhomed, files, home, asks);
        for (int i : unhomed) {
            if (home.get(i).isEmpty()) home.get(i).addAll(files.keySet()); // nothing located: the whole tree, as before
        }

        Map<Integer, Boolean> counted = new LinkedHashMap<>();
        Map<Integer, List<String>> outsideTree = new LinkedHashMap<>();
        Map<Integer, String> open = new LinkedHashMap<>();
        Set<Integer> leftOut = new java.util.HashSet<>();
        List<Integer> pending = new ArrayList<>(home.keySet());
        for (int round = 0; round < MAX_ROUNDS && !pending.isEmpty(); round++) {
            List<Integer> again = new ArrayList<>();
            for (List<Integer> batch : pack(pending, home, files, structuralNotes)) {
                java.util.LinkedHashSet<String> whole = new java.util.LinkedHashSet<>();
                for (int i : batch) whole.addAll(home.get(i));
                Evidence ev = buildBatchPrompt(subject, features, batch, files, whole, structuralNotes);
                String response = asks.ask(ev.prompt());
                if (response == null) {
                    for (int i : batch) open.put(i, "no answer came back");
                    continue;
                }
                Map<Integer, Boolean> verdicts = parse(response, batch.size());
                Map<Integer, List<String>> needs = parseNeeds(response, batch.size(), files);
                Map<Integer, List<String>> absent = absentNeeds(response, batch.size(), files);
                for (int k = 1; k <= batch.size(); k++) {
                    int criterion = batch.get(k - 1);
                    Boolean v = verdicts.get(k);
                    if (Boolean.FALSE.equals(v) || (Boolean.TRUE.equals(v) && ev.complete())) {
                        counted.put(criterion, v);
                    } else if (needs.containsKey(k) && home.get(criterion).addAll(needs.get(k))) {
                        again.add(criterion);
                    } else if (v == null && !needs.containsKey(k) && absent.containsKey(k)) {
                        // T6-T: it asks only for files this tree does not have -- the criterion is about something
                        // outside the tree (rule-extraction run 2026-10-19_01-35-23: "the line count in
                        // module_closures.py is 14,814", a measurement of another repository copied from the
                        // ticket). Asking again cannot answer it, and leaving it unanswered deferred every closure.
                        outsideTree.put(criterion, absent.get(k));
                    } else if (Boolean.TRUE.equals(v)) {
                        open.put(criterion, "it passed on cropped files (" + ev.describeGaps() + ")");
                    } else if (v == null && !needs.containsKey(k)) {
                        open.put(criterion, LEFT_OUT);
                        if (leftOut.add(criterion)) again.add(criterion);
                    } else {
                        open.put(criterion, "it asks for files it was shown");
                    }
                }
            }
            pending = again;
        }
        if (!leftOut.isEmpty()) {
            log.info("T4-ME: the replies left out {} of {} criteria -- asked again, {} judged", leftOut.size(), features.size(),
                    leftOut.stream().filter(c -> counted.containsKey(c) || outsideTree.containsKey(c)).count());
        }
        List<Verdict> verdicts = new ArrayList<>();
        for (int i = 1; i <= features.size(); i++) {
            Boolean v = counted.get(i);
            if (v != null) verdicts.add(v ? new Met("") : new NotMet(""));
            else if (outsideTree.containsKey(i)) verdicts.add(new OutsideTheFiles(outsideTree.get(i)));
            else verdicts.add(new NotJudged(open.getOrDefault(i, "no verdict on whole files within " + MAX_ROUNDS + " rounds")));
        }
        log.info("T6-T: decentralized verification -- {} of {} criteria answered on whole files{}", counted.size(),
                features.size(), outsideTree.isEmpty() ? "" : ", " + outsideTree.keySet() + " ask only for files not among these");
        return new Judged(verdicts);
    }

    /** The files whose class a criterion names, as a word -- main sources before tests. */
    static java.util.LinkedHashSet<String> namedFiles(String criterion, Map<String, String> files) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        if (criterion == null) return out;
        List<String> paths = new ArrayList<>(files.keySet());
        paths.sort(java.util.Comparator.comparing((String p) -> p.replace('\\', '/').contains("/src/test/")
                || p.replace('\\', '/').startsWith("src/test/")));
        for (String path : paths) {
            String p = path.replace('\\', '/');
            if (!p.endsWith(".java")) continue;
            String simple = p.substring(p.lastIndexOf('/') + 1, p.length() - ".java".length());
            if (Pattern.compile("\\b" + Pattern.quote(simple) + "\\b").matcher(criterion).find()) out.add(path);
        }
        return out;
    }

    /** Criteria into calls whose home files fit whole beside the outline of the rest; a criterion too large goes alone. */
    private List<List<Integer>> pack(List<Integer> criteria, Map<Integer, java.util.LinkedHashSet<String>> home,
                                     Map<String, String> files, String structuralNotes) {
        int notes = structuralNotes == null ? 0 : structuralNotes.length();
        int budget = fileBudget(notes + 2_000);
        List<List<Integer>> batches = new ArrayList<>();
        List<Integer> current = new ArrayList<>();
        java.util.Set<String> shown = new java.util.HashSet<>();
        int used = 0;
        for (int c : criteria) {
            int add = 0;
            for (String f : home.get(c)) if (!shown.contains(f)) add += files.getOrDefault(f, "").length();
            int outline = outlineChars(files, shown, home.get(c));
            if (!current.isEmpty() && used + add + outline > budget) {
                batches.add(current);
                current = new ArrayList<>();
                shown = new java.util.HashSet<>();
                used = 0;
                add = 0;
                for (String f : home.get(c)) add += files.getOrDefault(f, "").length();
            }
            current.add(c);
            shown.addAll(home.get(c));
            used += add;
        }
        if (!current.isEmpty()) batches.add(current);
        return batches;
    }

    private static int outlineChars(Map<String, String> files, java.util.Set<String> shown, java.util.Set<String> adding) {
        int n = 0;
        for (String f : files.keySet()) if (!shown.contains(f) && !adding.contains(f)) n += f.length() + 60;
        return n;
    }

    /** One call of the decentralized verification: its criteria (numbered 1..k), its files whole, the rest outlined. */
    private Evidence buildBatchPrompt(String subject, List<String> features, List<Integer> batch, Map<String, String> files,
                                      java.util.Set<String> whole, String structuralNotes) {
        StringBuilder sb = new StringBuilder("GOAL:\n").append(subject != null ? subject : "(none)").append("\n\nREQUIREMENTS:\n");
        for (int k = 0; k < batch.size(); k++) sb.append(k + 1).append(". ").append(features.get(batch.get(k) - 1)).append("\n");
        if (structuralNotes != null && !structuralNotes.isBlank()) sb.append("\n").append(structuralNotes.strip()).append("\n");
        StringBuilder outline = new StringBuilder("\nREFERENCED, NOT SHOWN (the rest of the project: each file's declarations only):\n");
        for (Map.Entry<String, String> e : files.entrySet()) {
            if (whole.contains(e.getKey())) continue;
            List<String> decls = com.walpro.autobuilder.structure.DefaultProjectStructureSummarizer.summarizeContent(e.getValue());
            outline.append("  ").append(e.getKey()).append(decls.isEmpty() ? "" : " -- " + String.join("; ",
                    decls.subList(0, Math.min(12, decls.size()))).replaceAll("\\s+", " ")).append("\n");
        }
        int budget = fileBudget(sb.length() + outline.length() + 800);
        if (outline.length() > budget / 4) {         // a large tree: its paths only, so the files keep the room
            outline = new StringBuilder("\nREFERENCED, NOT SHOWN (the rest of the project):\n");
            for (String f : files.keySet()) if (!whole.contains(f)) outline.append("  ").append(f).append("\n");
            budget = fileBudget(sb.length() + outline.length() + 800);
        }
        sb.append("\nSHOWN WHOLE (the files these requirements are about):\n");
        List<String> cropped = new ArrayList<>();
        List<Map.Entry<String, String>> shown = new ArrayList<>();
        for (String f : whole) shown.add(Map.entry(f, files.getOrDefault(f, "")));
        appendFiles(sb, shown, budget, cropped);
        sb.append(outline);
        sb.append("""

                For EACH requirement, answer with exactly one line:
                <requirement number>. ✓ <requirement text>   (when the shown files satisfy it)
                <requirement number>. ✗ <requirement text>   (when they do not)
                <requirement number>. ? needs <path>         (when you cannot judge it without a file listed under REFERENCED)
                """);
        return new Evidence(sb.toString(), List.copyOf(cropped), 0);
    }

    /** The note a file cropped to the room left ends with, at most this long. */
    private static final int CROP_NOTE_CHARS = 48;

    /**
     * Appends {@code files} within {@code budget} characters, each file's heading counted (T1-ID: 283 files' headings
     * uncounted put a prompt 5,000 tokens over the window, which the model server then cut to its last half). A file
     * that does not fit whole is cropped to the room left -- a partial view is still worth something to a criterion
     * about another part of it -- and once not even a heading fits, the rest are counted in one line. Every file not
     * shown whole is added to {@code cropped}, so a verdict on them is never taken for one on complete evidence.
     */
    static void appendFiles(StringBuilder sb, List<Map.Entry<String, String>> files, int budget, List<String> cropped) {
        int remaining = budget;
        for (int i = 0; i < files.size(); i++) {
            String path = files.get(i).getKey();
            String content = files.get(i).getValue();
            String heading = "=== " + path + " ===\n";
            if (remaining < heading.length() + CROP_NOTE_CHARS) {
                for (int j = i; j < files.size(); j++) cropped.add(files.get(j).getKey());
                sb.append("... (").append(files.size() - i).append(" further file(s) not shown: no room left in this"
                        + " prompt)\n");
                return;
            }
            sb.append(heading);
            remaining -= heading.length();
            if (content.length() + 1 <= remaining) {
                sb.append(content).append("\n");
                remaining -= content.length() + 1;
            } else {
                int keep = Math.max(0, remaining - CROP_NOTE_CHARS);
                sb.append(content, 0, keep).append("\n... (").append(content.length() - keep)
                        .append(" characters truncated)\n");
                cropped.add(path);
                remaining = 0;
            }
        }
    }

    /** The locating pass: from the outlines alone, which files each unhomed criterion is about. */
    private void locate(String subject, List<String> features, List<Integer> unhomed, Map<String, String> files,
                        Map<Integer, java.util.LinkedHashSet<String>> home, Asks asks) {
        StringBuilder sb = new StringBuilder("GOAL:\n").append(subject != null ? subject : "(none)").append("\n\nREQUIREMENTS:\n");
        for (int k = 0; k < unhomed.size(); k++) sb.append(k + 1).append(". ").append(features.get(unhomed.get(k) - 1)).append("\n");
        // T1-ID: the list is bounded like the batch prompt's outline -- declarations, else paths only, else as many
        // paths as fit and a count of the rest -- so a large tree never sends this pass over the window.
        StringBuilder listing = new StringBuilder("\nPROJECT FILES (declarations only):\n");
        for (Map.Entry<String, String> e : files.entrySet()) {
            List<String> decls = com.walpro.autobuilder.structure.DefaultProjectStructureSummarizer.summarizeContent(e.getValue());
            listing.append("  ").append(e.getKey()).append(decls.isEmpty() ? "" : " -- " + String.join("; ",
                    decls.subList(0, Math.min(12, decls.size()))).replaceAll("\\s+", " ")).append("\n");
        }
        int room = fileBudget(sb.length() + 600);
        if (listing.length() > room) {
            listing = new StringBuilder("\nPROJECT FILES (paths only -- the project is larger than this prompt can outline):\n");
            int listed = 0;
            for (String path : files.keySet()) {
                if (listing.length() + path.length() + 3 > room - 80) break;
                listing.append("  ").append(path).append("\n");
                listed++;
            }
            if (listed < files.size()) {
                listing.append("  ... (").append(files.size() - listed).append(" further files not listed: no room)\n");
            }
        }
        sb.append(listing);
        sb.append("""

                For EACH requirement, answer with exactly one line naming the files (paths exactly as listed, at most 4)
                that implement it or are needed to judge it:
                <requirement number>. <path>, <path>
                or
                <requirement number>. none
                """);
        String response = asks.ask(sb.toString());
        if (response == null) return;
        Matcher m = LOCATE_LINE.matcher(response);
        while (m.find()) {
            int k = Integer.parseInt(m.group(1));
            if (k < 1 || k > unhomed.size()) continue;
            for (String part : m.group(2).split(",")) {
                String path = part.strip().replaceAll("^`|`$", "");
                if (files.containsKey(path)) home.get(unhomed.get(k - 1)).add(path);
            }
        }
    }

    /** "N. ? needs a, b" lines, keeping only paths that are files of the tree (a bare file name naming exactly one). */
    static Map<Integer, List<String>> parseNeeds(String raw, int count, Map<String, String> files) {
        return needs(raw, count, files, true);
    }

    /**
     * "N. ? needs a, b" lines, keeping only the names that are no file of the tree -- neither a path of it, nor the
     * file name of any of its files, nor a folder holding any of them. A name that matches some file by its name alone
     * is a file the model did not spell out, and a folder of the tree ("? needs src/test", rule-extraction run
     * 2026-10-19_09-42-46) is files it did not list -- neither is a sign the criterion is about something outside.
     * Only a name written as a file path counts at all: "? needs PROJECT TEST RUN" (run 2026-10-19_12-13-46) asks
     * for evidence, not a file, and says nothing about what the tree lacks. And a file missing from one of the
     * tree's own folders is the project's gap -- a class not written yet -- never something outside it: only a
     * path none of whose folders the tree has (a bare name, or another repository's layout) counts.
     */
    static Map<Integer, List<String>> absentNeeds(String raw, int count, Map<String, String> files) {
        return needs(raw, count, files, false);
    }

    private static Map<Integer, List<String>> needs(String raw, int count, Map<String, String> files, boolean present) {
        Map<Integer, List<String>> out = new LinkedHashMap<>();
        Matcher m = NEEDS_LINE.matcher(raw);
        while (m.find()) {
            int k = Integer.parseInt(m.group(1));
            if (k < 1 || k > count) continue;
            List<String> paths = new ArrayList<>();
            for (String part : m.group(2).split(",")) {
                String path = part.strip().replaceAll("^`|`$", "");
                if (path.isEmpty()) continue;
                List<String> byName = sameName(path, files);
                if (present) {
                    if (files.containsKey(path)) paths.add(path);
                    else if (byName.size() == 1) paths.add(byName.get(0));
                } else if (looksLikeFile(path) && !files.containsKey(path) && byName.isEmpty() && !holdsFiles(path, files)
                        && !inTreeFolder(path, files)) {
                    paths.add(path);
                }
            }
            if (!paths.isEmpty()) out.put(k, paths);
        }
        return out;
    }

    /** Whether {@code name} is written as a file path: no spaces, and a file name with an extension. */
    private static final Pattern FILE_PATH = Pattern.compile("[^\\s]*[^/\\s.][^/\\s]*\\.[A-Za-z0-9]{1,8}");

    static boolean looksLikeFile(String name) {
        return FILE_PATH.matcher(name).matches();
    }

    /** Whether some folder {@code path} names on the way to its file is a folder of the tree. */
    private static boolean inTreeFolder(String path, Map<String, String> files) {
        String p = path.replace('\\', '/').replaceAll("^\\./", "");
        for (int i = p.indexOf('/'); i > 0; i = p.indexOf('/', i + 1)) {
            if (holdsFiles(p.substring(0, i), files)) return true;
        }
        return false;
    }

    /** Whether {@code path} is a folder of the tree: some file of it lies under that path. */
    private static boolean holdsFiles(String path, Map<String, String> files) {
        String dir = path.replace('\\', '/').replaceAll("^\\./", "").replaceAll("/+$", "") + "/";
        if (dir.equals("/")) return true;
        for (String f : files.keySet()) {
            String q = f.replace('\\', '/');
            if (q.startsWith(dir) || q.contains("/" + dir)) return true;
        }
        return false;
    }

    /** The tree's files whose file name is {@code path}'s file name. */
    private static List<String> sameName(String path, Map<String, String> files) {
        String p = path.replace('\\', '/');
        String name = p.substring(p.lastIndexOf('/') + 1);
        List<String> out = new ArrayList<>();
        for (String f : files.keySet()) {
            String q = f.replace('\\', '/');
            if (q.substring(q.lastIndexOf('/') + 1).equals(name)) out.add(f);
        }
        return out;
    }

    /** The prompts of one judgement, up to {@link #MAX_ASKS}. */
    private final class Asks {
        private int made;

        /** One verification call; null on failure or an empty answer. */
        private String ask(String prompt) {
            if (made++ >= MAX_ASKS) {
                log.warn("T4-ME: a judgement stopped asking after {} prompts", MAX_ASKS);
                return null;
            }
            try {
                List<Message> messages = List.of(new Message("system", SYSTEM_PROMPT), new Message("user", prompt));
                ResponseEntity<ChatResponse> r;
                try (var llmPurpose = com.walpro.autobuilder.client.LlmCallContext.scopeIfUnscoped("criteria-verification")) {
                    r = llmClient.ask(messages);
                }
                String response = r.getBody() != null ? r.getBody().getFirstContent() : null;
                return response == null || response.isBlank() ? null : response;
            } catch (Exception e) {
                log.warn("T6-T: a verification call failed ({}) -- no observation from it", e.getMessage());
                return null;
            }
        }
    }

    private Evidence buildPrompt(String subjectDescription, List<String> criteria, Map<String, String> output,
                               String structuralNotes) {
        StringBuilder sb = new StringBuilder();
        sb.append("GOAL:\n").append(
                subjectDescription != null ? subjectDescription : "(none)");
        sb.append("\n\nREQUIREMENTS:\n");
        for (int i = 0; i < criteria.size(); i++) {
            sb.append(i + 1).append(". ").append(criteria.get(i)).append("\n");
        }
        if (structuralNotes != null && !structuralNotes.isBlank()) {
            sb.append("\n").append(structuralNotes.strip()).append("\n");
        }
        sb.append("\nCURRENT PROJECT FILES:\n");
        int omitted = 0;
        List<String> cropped = new ArrayList<>();
        List<Map.Entry<String, String>> shown = new ArrayList<>();
        for (Map.Entry<String, String> e : output.entrySet()) {
            if (shown.size() >= MAX_FILES) {
                omitted = output.size() - MAX_FILES;
                break;
            }
            shown.add(Map.entry(e.getKey(), e.getValue() != null ? e.getValue() : ""));
        }
        appendFiles(sb, shown, fileBudget(sb.length() + 400), cropped);
        if (omitted > 0) sb.append("... (").append(omitted).append(" more files omitted)\n");
        sb.append("""

                For EACH requirement, answer with exactly one line:
                <requirement number>. ✓ <requirement text>   (when the current files satisfy it)
                <requirement number>. ✗ <requirement text>   (when they do not)
                """);
        return new Evidence(sb.toString(), List.copyOf(cropped), omitted);
    }

    /**
     * T2-FI: the prompt, and what it could not fit.
     *
     * <p>The gaps travel WITH the prompt because the caller is the only party that can act on them.
     * Before this the service knew it had cropped a file — it wrote "… (N lines truncated)" into the
     * text — and told nobody, so a verdict formed on cropped evidence was indistinguishable from one
     * formed on all of it.
     */
    private record Evidence(String prompt, List<String> croppedFiles, int omittedFiles) {
        boolean complete() {
            return croppedFiles.isEmpty() && omittedFiles == 0;
        }

        String describeGaps() {
            List<String> parts = new ArrayList<>();
            if (!croppedFiles.isEmpty()) parts.add("cropped " + String.join(", ", croppedFiles));
            if (omittedFiles > 0) parts.add(omittedFiles + " file(s) omitted entirely");
            return String.join("; ", parts);
        }
    }

    /** Parses {@code <n>. ✓/✗ <text>} lines; indices outside [1, criterionCount] are ignored. */
    Map<Integer, Boolean> parse(String raw, int criterionCount) {
        Map<Integer, Boolean> out = new LinkedHashMap<>();
        Matcher m = ASSESSMENT_LINE.matcher(raw);
        while (m.find()) {
            int idx = Integer.parseInt(m.group(1));
            if (idx < 1 || idx > criterionCount) continue;
            out.put(idx, "✓".equals(m.group(2)));
        }
        return out;
    }
}
