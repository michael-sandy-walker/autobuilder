package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.capability.api.Capability;
import com.walpro.autobuilder.capability.api.TestReviewCapability;
import com.walpro.autobuilder.capability.api.TestWritingCapability;
import com.walpro.autobuilder.capability.api.TrialImplementationCapability;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.port.BuildTool;
import com.walpro.autobuilder.port.CapabilityRunner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.InitializerDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.walpro.autobuilder.structure.JavaSources;
import com.walpro.autobuilder.build.BuildBench;
import com.walpro.autobuilder.build.DerivedTestAuthority;
import com.walpro.autobuilder.build.TestBench;
import com.walpro.autobuilder.structure.DerivedTestsFile;
import com.walpro.autobuilder.structure.DerivedTestsFile.Entry;
import com.walpro.autobuilder.structure.DerivedTestsFile.Status;
import com.walpro.autobuilder.platform.FileService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.walpro.autobuilder.run.goal.SeedRequirements;
/**
 * T6-U: the tests a change is held to, written from the requirements' own wording BEFORE the code changes, then
 * frozen -- for a target whose specification tests are withheld from the loop.
 *
 * <p><b>The defect this closes.</b> Batch field105 ran the band-1 ladder cases with their specification tests
 * withheld: 0 of 6 true completions against 6 of 6 with the tests given, five of them false completions. In none
 * was the code beyond the model; in every one a behaviour the seed states was never tested, because the only tests
 * were the loop's own, written beside the code they were meant to check, or none at all.
 *
 * <p><b>How, and why this way -- each part kept only where the offline replay showed it helps</b>
 * ({@code scripts/claim_tests/}, the T6-U appends of 2026-10-24/25; the user's design, 2026-10-24):
 * <ol>
 *   <li><b>Divide and conquer.</b> Each requirement is split into ATOMIC claims, one situation and one expected
 *       outcome each, with the source of that outcome: stated by the wording, a fact of the runtime (computed in the
 *       test from the runtime, never written as a literal), or open (no test). One test per claim. The one-pass
 *       writing of a whole requirement's test was right 6 times in 27; claims were right 120 times in 125.</li>
 *   <li><b>A throwaway implementation as the check.</b> {@value #SPIKES} implementation of the change, written from
 *       the wording without ever seeing the tests; a claim's test is kept only when it passes there. The replay (three
 *       implementations): no wrong test passed any, every requirement kept tests. A reading reviewer accepted 26 of 27 one-pass
 *       tests, wrong ones included, and a judge deciding "test or implementation" kept two contradicting tests
 *       unanimously -- so no model reading decides here.</li>
 *   <li><b>Not built, measured useless:</b> a vote over several writings of a claim (agreement was total on wrong
 *       claims too).</li>
 * </ol>
 * The price: a right claim every throwaway implementation gets wrong is dropped -- the spikes share the model's
 * blind spots (receiver-questions: every one missed the compiler's record-component form). A dropped test is written
 * once more from the runner's report ({@link #rewrite}), since most are broken tests of right claims; a requirement is
 * then the gate's when it has an accepted test and every text it quotes is used by one ({@link #answeredBy});
 * otherwise it stays a reading, as before. At a completion point, the dropped tests of a requirement still open are
 * run on the project's own code, one more implementation that never saw them ({@link #acceptOnProjectCode}).
 *
 * <p><b>Which lines.</b> Only an obligation the operator marked {@code gate: derived-test} -- which gate answers
 * which line is the operator's declaration ({@link SeedRequirements#GATE_MARKER}), never inferred from wording.
 * The writing runs in the background when the root is set; closure waits while it does
 * ({@link GoalProgression}), and a green suite is not the objective until every marked line is the gate's
 * ({@link ObjectiveMetClosure}).
 */
@Slf4j
@Component
@com.walpro.autobuilder.platform.StateHolder(
        value = com.walpro.autobuilder.platform.StateBucket.DERIVED_DO_NOT_RESTORE,
        note = "the accepted tests live in meta/derived-tests.json and the spikes under meta/derived-spikes; this holds "
                + "only a review cache, unsent notes and whether a writing is under way")
@ConditionalOnProperty(name = "autobuilder.obligations.derived-tests", havingValue = "true", matchIfMissing = true)
public class DerivedTests implements DerivedTestAuthority {

    /**
     * Throwaway implementations a claim's test is checked on. One, not the replay's three (T1-GG, 2026-11-02): the replay
     * sent no reasoning effort and its answers varied; the run sends temperature 0 and reasoning effort none, so the
     * same prompt gives the same implementation -- in 9 of 10 kept writings the three were byte-identical, three
     * spikes' writing time for one spike's check. Varied at "low", nine spikes still all missed the one form the
     * spikes are blind to; the project's own code is the independent second check ({@link #acceptOnProjectCode}).
     */
    static final int SPIKES = 1;

    static final String TEST_ROOT = "src/test/";
    static final String MAIN_ROOT = "src/main/";
    /** Where the throwaway implementations are kept (a later proposal for a frozen test is run on them too). */
    static final String SPIKES_DIR = "meta/derived-spikes";

    private static final Pattern QUOTED = Pattern.compile("\"([^\"]{3,})\"|`([^`]{3,})`");
    private static final ObjectMapper JSON = new ObjectMapper();

    /** Repaired implementations per writing, and feedback rounds per repair: as the offline replay measured. */
    static final int REPAIRS = 3;
    static final int ROUNDS = 3;

    /** What the log and the journal name the writing by: it belongs to no cycle. */
    private static final String WORK = "derived-tests";

    private final TestWritingCapability writer;
    private final TrialImplementationCapability implementer;
    private final TestReviewCapability reviewer;
    private final CapabilityRunner runner;
    private final FileService files;

    private TestBench bench;

    /**
     * Where a finished writing is kept for the next run of the same case: what was written depends only on the seed,
     * the obligations and the tree it started from, so a run with all three unchanged reuses it instead of spending
     * the writing again (~20 and ~50 minutes on the band-1 cases). Blank: no reuse.
     */
    @Value("${autobuilder.obligations.derived-tests-cache:${user.home}/.autobuilder/derived-tests-cache}")
    private String cacheDir = "";

    void setCacheDir(String cacheDir) {
        this.cacheDir = cacheDir;
    }

    private volatile boolean pending;

    /** A writing a withdrawn capability held back, with the key of the tree it was to start from. */
    private record HeldBack(String seedText, String key) {}

    private volatile HeldBack heldBack;

    private final ExecutorService background = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "derived-tests");
        t.setDaemon(true);
        return t;
    });

    /** Review verdicts per proposed text, so a proposal reaching several writers is judged once. */
    private final Map<String, Boolean> contested = new ConcurrentHashMap<>();

    private final List<String> notes = new ArrayList<>();

    public DerivedTests(TestWritingCapability writer, TrialImplementationCapability implementer,
                        TestReviewCapability reviewer, CapabilityRunner runner, FileService files) {
        this.writer = answering(writer, TestWritingCapability.CONTRACT);
        this.implementer = answering(implementer, TrialImplementationCapability.CONTRACT);
        this.reviewer = answering(reviewer, TestReviewCapability.CONTRACT);
        this.runner = runner;
        this.files = files;
    }

    private static <T extends Capability<?, ?>> T answering(T capability, CapabilityContract contract) {
        if (!capability.descriptor().contracts().contains(contract)) {
            throw new IllegalArgumentException(capability.descriptor().reference() + " does not answer the contract " + contract);
        }
        return capability;
    }

    @Autowired(required = false)
    void wireBuilds(BuildTool buildExecutor,
                    @Value("${autobuilder.build.test-gate.command:mvn test}") String testCommand) {
        this.bench = new BuildBench(buildExecutor, testCommand);
    }

    void setBench(TestBench bench) {
        this.bench = bench;
    }

    TestBench bench() {
        return bench;
    }

    /** T4-EC slice 1: the specification the marked requirements are read against; optional (none without it). */
    @Autowired(required = false)
    void usePurpose(com.walpro.autobuilder.goal.purpose.PurposeService purposeService) {
        this.purposeService = purposeService;
    }

    private com.walpro.autobuilder.goal.purpose.PurposeService purposeService;

    /** The goal the writing serves; optional (the calls are recorded under no goal without it). */
    @Autowired(required = false)
    void useGoals(GoalTree goals) {
        this.goals = goals;
    }

    private GoalTree goals;

    private String specification() {
        String spec = purposeService == null ? null : purposeService.ledgerSpecification();
        return spec == null ? "" : spec;
    }

    /** One atomic claim of a requirement. */
    record Claim(String requirement, TestWritingCapability.Claim said) {
        String text() {
            return said.text();
        }
    }

    /** True while the tests are being written, or are to be written once a withdrawn capability is allowed again. */
    public boolean pending() {
        return pending || heldBack != null;
    }

    /**
     * T4-ME: why the tests of a marked requirement cannot be written: the project journal does not let the test writer or
     * the trial implementer be asked. Empty when both may be, or when every marked requirement has been written for.
     */
    public Optional<String> withheld() {
        Set<String> written = new LinkedHashSet<>();
        List<String> marked = requirements();
        if (marked.isEmpty()) return Optional.empty();
        for (Entry e : DerivedTestsFile.read(files)) written.add(e.requirement());
        return written.containsAll(marked) ? Optional.empty() : runner.withheld(writer).or(() -> runner.withheld(implementer));
    }

    /** Goes on with a writing a withdrawn capability held back, once it is allowed again. */
    public void goOn() {
        HeldBack was = heldBack;
        if (was == null || pending || withheld().isPresent()) return;
        log.warn("T4-ME: the requirements' tests can be written again -- going on");
        // kept for reuse only when it still starts from the tree the key was taken of
        submit(was.seedText(), was.key() != null && was.key().equals(cacheKey(was.seedText())) ? was.key() : null);
    }

    /** The journal does not let a capability be asked. */
    private static final class Withheld extends RuntimeException {
        Withheld(String why) {
            super(why);
        }
    }

    /**
     * The capability's answer. One that is withheld or fails ends the writing with nothing recorded, so it can be made
     * again: what a call did not say must never stand as a test that was refused.
     */
    private <I, O> O asked(CapabilityRunner by, Capability<I, O> capability, I request, Predicate<O> usable) {
        runner.withheld(capability).ifPresent(why -> { throw new Withheld(why); });
        var root = goals == null ? null : goals.rootGoalEntity();
        var scope = new CapabilityRunner.Scope(WORK, root == null ? List.of() : List.of(root.getId()));
        return switch (by.run(capability, request, scope, usable)) {
            case CapabilityResult.Success<O> success -> success.output();
            case CapabilityResult.Failure<O> failure -> throw new IllegalStateException(failure.explanation());
        };
    }

    /** One test of many: a look, not an attempt (a writing has up to 150); what became of it is in the tests' own records. */
    private TestWritingCapability.Answer write(TestWritingCapability.Write request) {
        return asked(CapabilityRunner.unrecorded(), writer, request, answer -> true);
    }

    private TrialImplementationCapability.Answer implement(TrialImplementationCapability.Request request) {
        return asked(runner, implementer, request, answer -> answer instanceof TrialImplementationCapability.Change);
    }

    /** The requirements the operator marked {@code gate: derived-test}, markers removed. */
    public List<String> requirements() {
        return purposeService == null ? List.of() : purposeService.answeredByGate(SeedRequirements.GATE_DERIVED);
    }

    /**
     * The requirements the test gate now answers: each has an accepted test, and every text it quotes is used by one.
     *
     * <p>Not "every claim accepted": a claim's test that fails on every throwaway implementation is, nearly always, a
     * badly written test of a claim the accepted ones already check -- of the 194 dropped by five writings, about 190
     * fail on the ticket's real implementation too (2026-10-27) -- and one such test made a requirement with 5 to 17
     * accepted tests a reading (field111: 3 of 17 and 1 of 6 answered). What a dropped claim can still leave unchecked
     * shows where the requirement quotes an input: receiver-questions' record-component form, which the spikes all get
     * wrong, is the one quoted text no accepted test uses, and its requirement stays a reading.
     */
    public Set<String> acceptedRequirements() {
        Map<String, List<String>> kept = new LinkedHashMap<>();
        for (Entry e : DerivedTestsFile.read(files)) {
            List<String> texts = kept.computeIfAbsent(e.requirement(), r -> new ArrayList<>());
            if (e.accepted() && e.content() != null) texts.add(e.content());
        }
        Set<String> out = new LinkedHashSet<>();
        kept.forEach((r, texts) -> { if (answeredBy(r, texts)) out.add(r); });
        return out;
    }

    /** True when {@code tests} is not empty and every text {@code requirement} quotes is used by one of them. */
    static boolean answeredBy(String requirement, List<String> tests) {
        if (tests.isEmpty()) return false;
        Matcher m = QUOTED.matcher(requirement);
        while (m.find()) {
            Pattern quoted = quotedPattern(m.group(1) != null ? m.group(1) : m.group(2));
            if (tests.stream().noneMatch(t -> quoted.matcher(comparable(t)).find())) return false;
        }
        return true;
    }

    /** Why a test every throwaway implementation failed was accepted on the project's own code. */
    static final String ACCEPTED_ON_PROJECT = "failed on every throwaway implementation; passed on the project's own code,"
            + " which was written without it";

    /**
     * T1-GG: the dropped tests of each marked requirement no kept test answers, run on the project's own code; one that
     * passes there is accepted, as one passing on a throwaway implementation is. Returns the paths accepted.
     *
     * <p>Why: the throwaway implementations share the model's blind spots, so a right claim they all get wrong is
     * dropped -- receiver-questions' record-component form, which then refused every run, a correct one among them
     * (field112 run 2, 16/16). The project's code is one more implementation written from the same wording without
     * ever seeing those tests (they are never in the tree), so it checks them as a spike does. Offline over that case
     * (2026-11-02, seven trees): the correct 16/16 tree passes two of the six dropped tests, one of them the only test
     * using the requirement's second quoted failure; every 14/16 tree passes none, and the three tests the reference
     * implementation fails pass on no tree.
     *
     * <p>Called only at a completion point, where the suite is green, so a test accepted here sits beside every
     * accepted one.
     */
    public Set<String> acceptOnProjectCode() {
        if (bench == null || pending) return Set.of();
        Set<String> answered = acceptedRequirements();
        List<String> open = requirements().stream().filter(r -> !answered.contains(r)).toList();
        if (open.isEmpty()) return Set.of();
        List<Entry> entries = new ArrayList<>(DerivedTestsFile.read(files));
        Map<String, String> dropped = new LinkedHashMap<>();
        Path output;
        try {
            output = files.resolveSecurePath("output");
            for (Entry e : entries) {
                if (e.accepted() || e.path() == null || e.content() == null || !open.contains(e.requirement())) continue;
                // the bench deletes what it ran: never a file of the project's own under the same name
                if (Files.exists(output.resolve(e.path()))) continue;
                dropped.putIfAbsent(e.path(), e.content());
            }
        } catch (Exception e) {
            log.warn("T1-GG: could not read the dropped tests: {}", e.getMessage());
            return Set.of();
        }
        if (dropped.isEmpty()) return Set.of();
        Set<String> passed = new LinkedHashSet<>();
        // T4-MR: in a disposable copy -- the published tree is written only by the fenced publisher.
        try (var copy = com.walpro.autobuilder.build.CompileProbeWorkspace.copy(files.getRootDir(), output)) {
            bench.run(copy.directory(), dropped).forEach((p, ok) -> { if (ok) passed.add(p); });
        } catch (Exception e) {
            log.warn("T1-GG: could not copy the project to run the dropped tests: {}", e.getMessage());
            return Set.of();
        }
        log.warn("T1-GG: {} of {} dropped test(s) of {} unanswered requirement(s) pass on the project's own code{}",
                passed.size(), dropped.size(), open.size(), passed.isEmpty() ? "" : " -- accepted: " + passed);
        if (passed.isEmpty()) return Set.of();
        entries.replaceAll(e -> !e.accepted() && passed.contains(e.path()) && dropped.get(e.path()).equals(e.content())
                ? new Entry(e.requirement(), e.claim(), e.path(), e.content(), Status.ACCEPTED, ACCEPTED_ON_PROJECT) : e);
        try {
            DerivedTestsFile.write(files, entries);
        } catch (Exception e) {
            log.warn("T1-GG: could not record the tests accepted on the project's own code: {}", e.getMessage());
            return Set.of();
        }
        return passed;
    }

    /** True when nothing is being written and every marked requirement is answered by the test gate. */
    public boolean settled() {
        if (pending) return false;
        return acceptedRequirements().containsAll(requirements());
    }

    /**
     * Write and check the tests of every marked requirement that has none yet, in the background. Called where the
     * root goal is set, beside the obligations file it reads; tests already written are kept across restarts.
     */
    public void ensureFor(String seedText) {
        if (seedText == null || seedText.isBlank() || requirements().isEmpty()) return;
        pending = true;
        // The key of the starting tree is taken HERE, before the loop's first cycle can change the tree; taken on the
        // writer's thread it would race the loop and miss a kept writing.
        submit(seedText, DerivedTestsFile.read(files).isEmpty() ? cacheKey(seedText) : null);
    }

    private void submit(String seedText, String key) {
        pending = true;
        background.submit(() -> {
            try {
                ensureNow(seedText, key);
            } finally {
                pending = false;
            }
        });
    }

    /** As {@link #ensureFor}, on the caller's thread. */
    void ensureNow(String seedText) {
        ensureNow(seedText, DerivedTestsFile.read(files).isEmpty() ? cacheKey(seedText) : null);
    }

    private void ensureNow(String seedText, String key) {
        List<String> lines = requirements();
        if (lines.isEmpty()) return;
        pending = true;
        heldBack = null;
        try {
            List<Entry> entries = new ArrayList<>(DerivedTestsFile.read(files));
            entries.removeIf(e -> !lines.contains(e.requirement()));
            Set<String> done = new LinkedHashSet<>();
            for (Entry e : entries) done.add(e.requirement());
            List<String> todo = lines.stream().filter(l -> !done.contains(l)).toList();
            if (todo.isEmpty()) return;     // pending is cleared below
            if (key != null && reuse(key)) return;
            Map<String, String> tests = sources(TEST_ROOT);
            var material = new TestWritingCapability.Material(seedText, declarations(), tests);

            List<Claim> claims = new ArrayList<>();
            for (String requirement : todo) {
                var answer = asked(runner, writer, new TestWritingCapability.Claims(requirement, material, WORK),
                        a -> a instanceof TestWritingCapability.Found);
                var found = answer instanceof TestWritingCapability.Found f ? f.claims() : List.<TestWritingCapability.Claim>of();
                if (found.isEmpty()) {
                    log.warn("T6-U: no checkable claim in \"{}\"{} -- it stays a reading", requirement,
                            answer instanceof TestWritingCapability.Unusable no ? " (" + no.reason() + ")" : "");
                }
                found.forEach(c -> claims.add(new Claim(requirement, c)));
            }
            int counter = entries.size();
            Map<String, List<Claim>> written = new LinkedHashMap<>();   // test path -> the claims it checks
            Map<String, String> texts = new LinkedHashMap<>();          // test path -> test text
            Map<String, String> pathOfClaim = new LinkedHashMap<>();    // claim as compared -> test path
            List<Entry> unwritten = new ArrayList<>();
            for (Claim c : claims) {
                // field108's derivation of edit-hunks: 206 claims, 143 distinct -- the same claim stated under several
                // requirements. Written once; each requirement's entry points at the one test.
                String same = pathOfClaim.get(comparableClaim(c.text()));
                if (same != null) {
                    written.get(same).add(c);
                    continue;
                }
                String name = String.format("DerivedClaim%03dTest", ++counter);
                var answer = write(new TestWritingCapability.Write(c.said(), c.requirement(), material, name, null, WORK));
                if (answer instanceof TestWritingCapability.Unusable no) {
                    unwritten.add(new Entry(c.requirement(), c.text(), null, no.transcript(), Status.UNACCEPTED, no.reason()));
                    continue;
                }
                var test = (TestWritingCapability.Written) answer;
                if (!test.path().startsWith(TEST_ROOT)) {
                    unwritten.add(new Entry(c.requirement(), c.text(), null, test.content(), Status.UNACCEPTED,
                            "the test was to go to " + test.path() + ", outside " + TEST_ROOT));
                    continue;
                }
                String path = test.path();
                written.put(path, new ArrayList<>(List.of(c)));
                texts.put(path, test.content());
                pathOfClaim.put(comparableClaim(c.text()), path);
            }

            List<Path> spikes = spikes(seedText, tests);
            Map<String, Integer> passes = new LinkedHashMap<>();
            for (Path spike : spikes) {
                bench.run(spike, texts).forEach((p, ok) -> passes.merge(p, ok ? 1 : 0, Integer::sum));
            }
            Set<String> rewritten = spikes.isEmpty() ? Set.of() : rewrite(material, spikes, written, texts, passes);
            Set<String> recovered = spikes.isEmpty() ? Set.of() : repair(seedText, tests, written, texts, passes);
            for (Map.Entry<String, List<Claim>> w : written.entrySet()) {
                int n = passes.getOrDefault(w.getKey(), 0);
                boolean ok = n > 0 || recovered.contains(w.getKey());
                String reason = spikes.isEmpty() ? "no throwaway implementation compiled, so no test could be checked"
                        : n == 0 && ok ? "failed on every throwaway implementation; passed on a repaired one beside every"
                        + " accepted test"
                        : rewritten.contains(w.getKey()) ? "failed on every throwaway implementation; rewritten once from"
                        + " the runner's report, then passed on " + n + " of " + spikes.size()
                        : "passed on " + n + " of " + spikes.size() + " throwaway implementation(s)";
                for (Claim c : w.getValue()) {
                    entries.add(new Entry(c.requirement(), c.text(), w.getKey(), texts.get(w.getKey()),
                            ok ? Status.ACCEPTED : Status.UNACCEPTED, reason));
                }
                recordAttempt(w.getValue().get(0), w.getKey(), texts.get(w.getKey()), ok, reason);
            }
            entries.addAll(unwritten);
            DerivedTestsFile.write(files, entries);
            if (key != null && !spikes.isEmpty()) keep(key);   // a writing nothing could check is not worth reusing
            long accepted = entries.stream().filter(Entry::accepted).count();
            Set<String> answered = acceptedRequirements();
            log.warn("T6-U: {} claim(s) of {} requirement(s); {} test(s) accepted on {} throwaway implementation(s);"
                            + " {} of {} requirement(s) answered by the test gate{}", claims.size(), todo.size(), accepted,
                    spikes.size(), lines.stream().filter(answered::contains).count(), lines.size(),
                    answered.containsAll(lines) ? "" : " -- no kept test answers the rest, and closure is refused while they"
                            + " are open");
        } catch (Withheld e) {
            heldBack = new HeldBack(seedText, key);
            log.warn("T4-ME: the requirements' tests are not written: {}", e.getMessage());
        } catch (Exception e) {
            log.warn("T6-U: could not write the requirements' tests: {}", e.getMessage());
        } finally {
            pending = false;
        }
    }

    /** A claim as compared for repeats: case, punctuation and spacing aside -- nothing looser (unmeasured). */
    static String comparableClaim(String text) {
        return text.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").strip();
    }

    /** The seed, the obligations and the starting tree (sources and tests, build output aside), as one digest. */
    private String cacheKey(String seedText) {
        if (cacheDir == null || cacheDir.isBlank()) return null;
        try {
            // Who writes too: another writer, or another version of it, must never take over what this one wrote.
            StringBuilder sb = new StringBuilder().append(writer.descriptor().reference()).append('\u0000')
                    .append(implementer.descriptor().reference()).append('\u0000')
                    .append(seedText).append('\u0000')
                    .append(purposeService == null ? "" : purposeService.writtenText());
            Path out = files.resolveSecurePath("output");
            try (var walk = Files.walk(out)) {
                for (Path p : walk.filter(Files::isRegularFile).sorted().toList()) {
                    String rel = out.relativize(p).toString().replace('\\', '/');
                    if (rel.startsWith("target/") || rel.contains("/target/")) continue;
                    sb.append('\u0000').append(rel).append('\u0000').append(sha256(new String(Files.readAllBytes(p),
                            java.nio.charset.StandardCharsets.ISO_8859_1)));
                }
            }
            return sha256(sb.toString());
        } catch (Exception e) {
            return null;
        }
    }

    /** Copies a kept writing for {@code key} in: its tests and its throwaway implementations. False when none. */
    private boolean reuse(String key) {
        try {
            Path kept = Path.of(cacheDir, key);
            if (!Files.isRegularFile(kept.resolve("derived-tests.json"))) return false;
            files.writeFile(DerivedTestsFile.PATH, Files.readString(kept.resolve("derived-tests.json")));
            Path spikes = files.resolveSecurePath(SPIKES_DIR);
            deleteTree(spikes);
            if (Files.isDirectory(kept.resolve("spikes"))) copyTree(kept.resolve("spikes"), spikes);
            log.warn("T6-U: the requirements' tests were written before for this seed, these obligations and this"
                    + " starting tree -- reused from {} instead of written again", kept);
            return true;
        } catch (Exception e) {
            log.warn("T6-U: could not reuse the kept tests for {}: {}", key, e.getMessage());
            return false;
        }
    }

    /** Keeps this writing for the next run of the same case. */
    private void keep(String key) {
        try {
            Path kept = Path.of(cacheDir, key);
            deleteTree(kept);
            Files.createDirectories(kept);
            Files.writeString(kept.resolve("derived-tests.json"), DerivedTestsFile.readText(files));
            Path spikes = files.resolveSecurePath(SPIKES_DIR);
            if (Files.isDirectory(spikes)) copyTree(spikes, kept.resolve("spikes"));
        } catch (Exception e) {
            log.warn("T6-U: could not keep the tests for reuse: {}", e.getMessage());
        }
    }

    /**
     * Up to {@value #SPIKES} throwaway implementations of the change, written from the specification, the sources and
     * the existing tests -- never a claim's test -- each in a copy of the tree under {@value #SPIKES_DIR}; one that
     * does not compile is asked once more with the compiler's words, then dropped.
     */
    private List<Path> spikes(String seedText, Map<String, String> tests) throws Exception {
        List<Path> kept = new ArrayList<>();
        if (bench == null) return kept;
        Path output = files.resolveSecurePath("output");
        var request = new TrialImplementationCapability.Request(seedText, sources(MAIN_ROOT), tests, List.of(), null, WORK);
        for (int s = 1; s <= SPIKES; s++) {
            Path tree = files.resolveSecurePath(SPIKES_DIR + "/spike-" + s);
            deleteTree(tree);
            copyTree(output, tree);
            var answer = implement(request);
            String errors = null;
            int changed = 0;
            for (int attempt = 0; attempt < 2; attempt++) {
                changed += writeMain(tree, answer);
                // An answer that changes no source is not an implementation: the unchanged tree compiles, and every
                // claim test then fails on it (2026-10-27: three such answers, "I'll start by exploring the project
                // structure", and 141 of 143 tests dropped).
                errors = changed == 0 ? "changes no source" : bench.compiles(tree);
                if (errors == null || attempt == 1) break;
                answer = implement(changed == 0
                        ? request.after(answer, TrialImplementationCapability.Finding.CHANGES_NO_SOURCE, "")
                        : request.after(answer, TrialImplementationCapability.Finding.DOES_NOT_COMPILE, errors));
            }
            if (errors == null) kept.add(tree);
            log.info("T6-U: throwaway implementation {} {}", s, errors == null ? "compiles"
                    : changed == 0 ? "changes no source -- dropped" : "does not compile -- dropped");
        }
        return kept;
    }

    /**
     * A claim's test that failed on every throwaway implementation, written once more: the writer is shown what the
     * build reported for it on the first one, told that implementation may be the one that is wrong, and the rewrite
     * replaces the test only when the claim's quoted words are still in it and it then passes on a throwaway
     * implementation, as any new test must. Returns the paths whose test was replaced; {@code texts} and
     * {@code passes} are updated in place.
     *
     * <p>Why: the dropped tests of five writings, scored on the ticket's real implementation (2026-10-27), are nearly
     * all broken tests of right claims -- an edit block with no closing fence, an invented result type -- and
     * edit-hunks' "occurs N times" kept no test in any of three writings. A repaired implementation cannot recover
     * those; the test is what is wrong. Offline ({@code scripts/claim_tests/rewrite.py}): receiver-questions' writing,
     * 4 of 10 dropped tests rewritten and accepted, all 4 right on the real implementation and every reference tree.
     */
    private Set<String> rewrite(TestWritingCapability.Material material, List<Path> spikes, Map<String, List<Claim>> written,
                                Map<String, String> texts, Map<String, Integer> passes) {
        Map<String, String> again = new LinkedHashMap<>();
        long dropped = written.keySet().stream().filter(p -> passes.getOrDefault(p, 0) == 0).count();
        for (Map.Entry<String, List<Claim>> w : written.entrySet()) {
            String path = w.getKey();
            if (passes.getOrDefault(path, 0) > 0) continue;
            Claim c = w.getValue().get(0);
            String name = stem(fileName(path));
            String said = bench.report(spikes.get(0), path, texts.get(path));
            var answer = write(new TestWritingCapability.Write(c.said(), c.requirement(), material, name,
                    new TestWritingCapability.Earlier(path, texts.get(path), said), WORK));
            if (!(answer instanceof TestWritingCapability.Written test)) continue;
            if (missingQuotes(c.text(), test.content()).isPresent()) {
                log.info("T6-U: the rewrite of {} left out the claim's quoted words -- not used", name);
                continue;
            }
            again.put(path, test.content());
        }
        if (again.isEmpty()) return Set.of();
        Map<String, Integer> now = new LinkedHashMap<>();
        for (Path spike : spikes) bench.run(spike, again).forEach((p, ok) -> now.merge(p, ok ? 1 : 0, Integer::sum));
        Set<String> replaced = new LinkedHashSet<>();
        for (Map.Entry<String, String> r : again.entrySet()) {
            int n = now.getOrDefault(r.getKey(), 0);
            if (n == 0) continue;
            texts.put(r.getKey(), r.getValue());
            passes.put(r.getKey(), n);
            replaced.add(r.getKey());
        }
        log.warn("T6-U: {} claim test(s) failed on every throwaway implementation; {} rewritten, {} of them then passed"
                + " on one -- kept", dropped, again.size(), replaced.size());
        return replaced;
    }

    /**
     * The spikes' blind spot (field108/109: receiver-questions' record-component claims failed on every spike, so the
     * loop was never held to them, and with the tests given it solves that case 3 of 3): up to {@value #REPAIRS}
     * repaired implementations, each told the dropped claims (never their tests) and given, for up to {@value #ROUNDS}
     * rounds, what the runner reported for the ones still failing -- the loop's own way to a change. A round that
     * breaks an accepted test is undone. A dropped claim is recovered when a repair passes it while EVERY accepted test
     * passes beside it: one implementation then meets it and everything else, so it contradicts nothing accepted.
     * Measured offline (scripts/claim_tests/repair.py): no contradicting test kept in four repairs; the blind-spot
     * claims recovered in one repair of three -- hence several.
     */
    private Set<String> repair(String seedText, Map<String, String> tests, Map<String, List<Claim>> written,
                               Map<String, String> texts, Map<String, Integer> passes) throws Exception {
        Map<String, String> accepted = new LinkedHashMap<>();
        Map<String, String> dropped = new LinkedHashMap<>();
        texts.forEach((p, t) -> (passes.getOrDefault(p, 0) > 0 ? accepted : dropped).put(p, t));
        Set<String> recovered = new LinkedHashSet<>();
        if (dropped.isEmpty()) return recovered;
        Path output = files.resolveSecurePath("output");
        Map<String, String> sources = sources(MAIN_ROOT);
        Map<String, String> everything = new LinkedHashMap<>(accepted);
        everything.putAll(dropped);
        for (int r = 1; r <= REPAIRS && !dropped.isEmpty(); r++) {
            // A claim one repair recovered is accepted for the next: two recovered claims must hold together too.
            for (String p : recovered) if (dropped.containsKey(p)) accepted.put(p, dropped.remove(p));
            if (dropped.isEmpty()) break;
            var request = new TrialImplementationCapability.Request(seedText, sources, tests,
                    dropped.keySet().stream().map(p -> written.get(p).get(0).text()).toList(), null, WORK);
            Path tree = files.resolveSecurePath(SPIKES_DIR + "/repair-" + r);
            deleteTree(tree);
            copyTree(output, tree);
            var answer = implement(request);
            if (writeMain(tree, answer) == 0) {
                answer = implement(request.after(answer, TrialImplementationCapability.Finding.CHANGES_NO_SOURCE, ""));
                if (writeMain(tree, answer) == 0) {
                    log.info("T6-U: repaired implementation {} changes no source -- dropped", r);
                    continue;
                }
            }
            String errors = bench.compiles(tree);
            if (errors != null) {
                answer = implement(request.after(answer, TrialImplementationCapability.Finding.DOES_NOT_COMPILE, errors));
                writeMain(tree, answer);
                if (bench.compiles(tree) != null) {
                    log.info("T6-U: repaired implementation {} does not compile -- dropped", r);
                    continue;
                }
            }
            Path backup = null;
            for (int round = 0; round <= ROUNDS; round++) {
                Map<String, Boolean> res = bench.run(tree, everything);
                boolean acceptedHold = accepted.keySet().stream().allMatch(p -> Boolean.TRUE.equals(res.get(p)));
                if (!acceptedHold) {
                    if (backup != null) {
                        deleteTree(tree);
                        copyTree(backup, tree);
                    }
                    log.info("T6-U: repaired implementation {} round {} broke an accepted test -- undone", r, round);
                    break;
                }
                dropped.keySet().stream().filter(p -> Boolean.TRUE.equals(res.get(p))).forEach(recovered::add);
                List<String> still = dropped.keySet().stream().filter(p -> !Boolean.TRUE.equals(res.get(p))).toList();
                log.info("T6-U: repaired implementation {} round {}: {} of {} dropped claim(s) pass beside every accepted"
                        + " test", r, round, dropped.size() - still.size(), dropped.size());
                if (still.isEmpty() || round == ROUNDS) break;
                Path prev = files.resolveSecurePath(SPIKES_DIR + "/repair-" + r + "-previous");
                deleteTree(prev);
                copyTree(tree, prev);
                backup = prev;
                Map<String, String> stillTests = new LinkedHashMap<>();
                for (String p : still) stillTests.put(p, dropped.get(p));
                answer = implement(request.after(answer, TrialImplementationCapability.Finding.CLAIMS_NOT_MET,
                        bench.failures(tree, everything, stillTests.keySet())));
                writeMain(tree, answer);
                if (bench.compiles(tree) != null) {
                    deleteTree(tree);
                    copyTree(prev, tree);
                    log.info("T6-U: repaired implementation {} round {} did not compile -- undone", r, round + 1);
                }
            }
            deleteTree(files.resolveSecurePath(SPIKES_DIR + "/repair-" + r + "-previous"));
        }
        if (!recovered.isEmpty()) {
            log.warn("T6-U: {} claim test(s) that failed on every throwaway implementation passed on a repaired one beside"
                    + " every accepted test -- kept", recovered.size());
        }
        return recovered;
    }

    /** Writes the answer's files under src/main/ into {@code tree}; how many it wrote. */
    private int writeMain(Path tree, TrialImplementationCapability.Answer answer) throws java.io.IOException {
        if (!(answer instanceof TrialImplementationCapability.Change change)) return 0;
        int n = 0;
        for (Map.Entry<String, String> f : change.files().entrySet()) {
            if (!f.getKey().startsWith(MAIN_ROOT)) continue;
            Path p = tree.resolve(f.getKey()).normalize();
            if (!p.startsWith(tree)) continue;
            Files.createDirectories(p.getParent());
            Files.writeString(p, f.getValue());
            n++;
        }
        return n;
    }

    /** Every text the requirement quotes, compared without escapes or spacing, must appear in the test. */
    static Optional<String> missingQuotes(String requirement, String test) {
        String body = comparable(test);
        Matcher m = QUOTED.matcher(requirement);
        List<String> absent = new ArrayList<>();
        while (m.find()) {
            String quoted = m.group(1) != null ? m.group(1) : m.group(2);
            if (!quotedPattern(quoted).matcher(body).find()) absent.add(quoted);
        }
        return absent.isEmpty() ? Optional.empty()
                : Optional.of("the requirement quotes " + String.join(", ", absent.stream().map(q -> "\"" + q + "\"").toList())
                + ", and the test never uses " + (absent.size() == 1 ? "it" : "them"));
    }

    /**
     * A quoted text as a pattern: literal, except that a capital letter standing alone is a placeholder for one value
     * ("occurs N times" is written "occurs 2 times" by a test that checks it).
     */
    static Pattern quotedPattern(String quoted) {
        StringBuilder re = new StringBuilder();
        String text = comparable(quoted);
        Matcher placeholder = Pattern.compile("(?<![A-Za-z0-9_])[A-Z](?![A-Za-z0-9_])").matcher(text);
        int at = 0;
        while (placeholder.find()) {
            re.append(Pattern.quote(text.substring(at, placeholder.start()))).append("[A-Za-z0-9_.]+");
            at = placeholder.end();
        }
        re.append(Pattern.quote(text.substring(at)));
        return Pattern.compile(re.toString());
    }

    private static String comparable(String text) {
        return text.replace("\\", "").replaceAll("\\s+", " ").strip();
    }

    /**
     * A writer's text for a frozen test is accepted only as a new test would be -- it passes on a throwaway
     * implementation -- and, since a writer could weaken it there, only when the claim's quoted words are still in it
     * and a reading of the claim and the text (never the code) passes it as well.
     */
    @Override
    public boolean contest(String writer, String pathUnderOutput, String content) {
        List<Entry> entries = new ArrayList<>(DerivedTestsFile.read(files));
        Entry current = entries.stream().filter(e -> e.accepted() && pathUnderOutput.equals(e.path())).findFirst().orElse(null);
        if (current == null) return false;
        if (content.equals(current.content())) return true;
        String key = sha256(pathUnderOutput + '\u0000' + content);
        Boolean prior = contested.get(key);
        String reason;
        boolean ok;
        if (prior == null) {
            Optional<String> missing = missingQuotes(current.claim() == null ? current.requirement() : current.claim(), content);
            boolean onSpike = false;
            if (missing.isEmpty() && bench != null) {
                for (Path spike : keptSpikes()) {
                    if (Boolean.TRUE.equals(bench.run(spike, Map.of(pathUnderOutput, content)).get(pathUnderOutput))) {
                        onSpike = true;
                        break;
                    }
                }
            }
            if (missing.isPresent() || !onSpike) {
                ok = false;
                reason = missing.orElse("it passes on no throwaway implementation of the wording");
                contested.put(key, false);
            } else {
                String said;
                boolean checks = false;
                try {
                    switch (asked(runner, reviewer, new TestReviewCapability.Request(current.claim() == null
                                    ? current.requirement() : current.claim(), specification(), content, WORK),
                            answer -> answer instanceof TestReviewCapability.Reviewed)) {
                        case TestReviewCapability.Reviewed r -> {
                            checks = r.checksTheClaim();
                            said = !r.reason().isEmpty() ? r.reason() : checks ? "the review passed it" : "the review failed it";
                        }
                        case TestReviewCapability.Unusable no -> said = no.reason();
                    }
                    contested.put(key, checks);
                } catch (RuntimeException e) {
                    // not judged, so not remembered: the same text may be proposed again
                    said = "it could not be reviewed: " + e.getMessage();
                }
                ok = checks;
                reason = said;
            }
        } else {
            ok = prior;
            reason = ok ? "accepted earlier" : "the same text was judged earlier and not accepted";
        }
        synchronized (notes) {
            notes.add(ok ? "Your corrected version of " + pathUnderOutput + " was accepted: " + reason
                    : "Your corrected version of " + pathUnderOutput + " was NOT accepted, and the test stands as written: "
                    + reason);
        }
        if (!ok) {
            log.warn("T6-U: {} proposed a new text for {} -- not accepted: {}", writer, pathUnderOutput, reason);
            return false;
        }
        entries.replaceAll(e -> e.accepted() && pathUnderOutput.equals(e.path()) ? new Entry(e.requirement(), e.claim(),
                e.path(), content, Status.ACCEPTED, "rewritten by " + writer + ": " + reason) : e);
        try {
            DerivedTestsFile.write(files, entries);
        } catch (Exception e) {
            log.warn("T6-U: could not record the accepted new text of {}: {}", pathUnderOutput, e.getMessage());
            return false;
        }
        log.warn("T6-U: {} proposed a new text for {} -- accepted: {}", writer, pathUnderOutput, reason);
        return true;
    }

    private List<Path> keptSpikes() {
        List<Path> out = new ArrayList<>();
        try {
            Path dir = files.resolveSecurePath(SPIKES_DIR);
            if (!Files.isDirectory(dir)) return out;
            try (var list = Files.list(dir)) {
                for (Path p : list.sorted().toList()) {
                    // the spikes and the repaired implementations: a recovered claim passes only on the latter
                    if (Files.isDirectory(p) && !p.getFileName().toString().endsWith("-previous")
                            && bench.compiles(p) == null) out.add(p);
                }
            }
        } catch (Exception ignored) {
            // a spike that cannot be read checks nothing
        }
        return out;
    }

    @Override
    public void restoreInto(Path tree) {
        Path root = tree.toAbsolutePath().normalize();
        restoreTests(root.toString(), root);
    }

    private void restoreTests(String tree, Path candidateRoot) {
        int written = 0;
        for (Entry e : DerivedTestsFile.read(files)) {
            if (!e.accepted() || e.path() == null) continue;
            String rel = tree + "/" + e.path();
            try {
                if (candidateRoot != null) {
                    var relative = Path.of(e.path());
                    if (relative.isAbsolute() || !relative.normalize().equals(relative) || relative.startsWith("..")) {
                        throw new IOException("Invalid candidate test path");
                    }
                    var current = candidateRoot;
                    for (var segment : relative) {
                        current = current.resolve(segment);
                        if (Files.isSymbolicLink(current)) {
                            throw new IOException("Symbolic link in candidate test path");
                        }
                    }
                }
                if (files.exists(rel) && e.content().equals(files.readFile(rel))) continue;
                files.writeFile(rel, e.content());
                written++;
            } catch (Exception ex) {
                if (candidateRoot != null) {
                    throw new java.io.UncheckedIOException("Could not restore accepted test " + e.path(),
                            new IOException(ex));
                }
                log.warn("T6-U: could not write {}: {}", rel, ex.getMessage());
            }
        }
        if (written > 0) log.info("T6-U: wrote {} test(s) written from the requirements back into the tree", written);
    }

    @Override
    public String drainNotes() {
        synchronized (notes) {
            if (notes.isEmpty()) return null;
            String out = String.join("\n", notes);
            notes.clear();
            return out;
        }
    }

    /** Every claim's test and how it fared, appended -- the record a replay of the check is scored on. */
    static final String ATTEMPTS_PATH = "meta/derived-tests-attempts.ndjson";

    private void recordAttempt(Claim claim, String path, String content, boolean accepted, String reason) {
        try {
            var line = JSON.writeValueAsString(Map.of("requirement", claim.requirement(), "claim", claim.text(),
                    "source", claim.said().source().name(), "path", path, "content", content, "accepted", accepted, "reason", reason));
            Path f = files.resolveSecurePath(ATTEMPTS_PATH);
            Files.createDirectories(f.getParent());
            Files.writeString(f, line + "\n", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (Exception e) {
            log.warn("T6-U: could not record a claim's test: {}", e.getMessage());
        }
    }

    /** The main sources' declarations without their bodies: how the code is called, never what it does. */
    private Map<String, String> declarations() {
        Map<String, String> out = new LinkedHashMap<>();
        sources(MAIN_ROOT).forEach((path, text) -> {
            String o = outline(text);
            if (o != null) out.put(path, o);
        });
        return out;
    }

    public static String outline(String source) {
        CompilationUnit unit = JavaSources.parser().parse(source).getResult().orElse(null);
        if (unit == null) return null;
        unit.findAll(MethodDeclaration.class).forEach(m -> m.getBody().ifPresent(b -> m.setBody(new BlockStmt())));
        unit.findAll(ConstructorDeclaration.class).forEach(c -> c.setBody(new BlockStmt()));
        unit.findAll(InitializerDeclaration.class).forEach(i -> i.setBody(new BlockStmt()));
        return unit.toString();
    }

    /** The text files under {@code under} in the tree, the derived tests left out. */
    private Map<String, String> sources(String under) {
        Map<String, String> out = new java.util.TreeMap<>();
        try {
            Path root = files.resolveSecurePath("output");
            Path dir = root.resolve(under);
            if (!Files.isDirectory(dir)) return out;
            Set<String> derived = new java.util.HashSet<>();
            for (Entry e : DerivedTestsFile.read(files)) if (e.path() != null) derived.add(e.path());
            try (var walk = Files.walk(dir)) {
                for (Path p : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
                    String rel = root.relativize(p).toString().replace('\\', '/');
                    if (derived.contains(rel) || !isText(p)) continue;
                    out.put(rel, Files.readString(p));
                }
            }
        } catch (Exception e) {
            log.warn("T6-U: could not read {} for the requirements' tests: {}", under, e.getMessage());
        }
        return out;
    }

    private static boolean isText(Path p) {
        try {
            String type = Files.probeContentType(p);
            if (type != null) return type.startsWith("text/");
            byte[] head = Files.readAllBytes(p);
            for (int i = 0; i < Math.min(head.length, 2048); i++) if (head[i] == 0) return false;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static void copyTree(Path from, Path to) throws java.io.IOException {
        try (var walk = Files.walk(from)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                Path rel = from.relativize(p);
                if (rel.getNameCount() > 0 && rel.getName(0).toString().equals("target")) continue;
                Path t = to.resolve(rel.toString());
                if (Files.isDirectory(p)) Files.createDirectories(t);
                else Files.copy(p, t, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static void deleteTree(Path dir) throws java.io.IOException {
        if (!Files.exists(dir)) return;
        try (var walk = Files.walk(dir)) {
            for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(p);
        }
    }

    private static String sha256(String text) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String fileName(String path) {
        String p = path.replace('\\', '/');
        return p.substring(p.lastIndexOf('/') + 1);
    }

    private static String stem(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? fileName : fileName.substring(0, dot);
    }
}
