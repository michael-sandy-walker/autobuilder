package com.walpro.autobuilder.agent.evaluation;

import com.walpro.autobuilder.capability.api.CriteriaJudgementCapability;
import com.walpro.autobuilder.capability.api.CriteriaJudgementCapability.Section;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.port.CapabilityRunner;

import com.walpro.autobuilder.platform.StateBucket;
import com.walpro.autobuilder.platform.StateHolder;

import com.walpro.autobuilder.structure.WiringFactsAnalyzer;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.graph.agent.AgentGraphService;
import com.walpro.autobuilder.graph.evaluation.CriterionResultEntity;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * T4-BP step 1: per-criterion verification on the {@code #NoDiff} route. The null-eval
 * EVOLUTION_NOOP promotion path never runs an evaluation, so subgoals promoted that way leave
 * zero per-criterion observation in the graph (observed: the run that promoted {@code goal-f6d38fbe}
 * recorded no Criteria Progress at all). This service runs one focused LLM pass — acceptance
 * criteria against the <i>current</i> output files — and persists the results as
 * {@code CriterionResult} nodes (with the T4-BP-2 stable {@code criterionKey}), so the graph
 * accumulates pass/fail observations for subgoals that never merge.
 *
 * <p>T4-ME: the host of criteria judgement. It answers from the records and from what it remembers of an unchanged tree,
 * asks the {@link CriteriaJudgementCapability} for the rest, and says what the verdicts mean for a closure.
 *
 * <p>Originally recording-only; since run 18 (2026-07-06) the #NoDiff route also GATES on the
 * result — a fresh unmet criterion refuses the promotion (see CycleCoordinator), because a
 * recording that arrives after the promotion decision leaves a closed-but-unmet contradiction
 * the closure edge can only give up on.
 *
 * <p>Best-effort by contract: empty result on missing criteria, missing output, LLM failure, or
 * unparseable response — callers must treat empty as "no observation", never as "failed".
 */
@Slf4j
@Service
@StateHolder(value = StateBucket.DERIVED_DO_NOT_RESTORE,
        note = "the field held here is a per-run cost counter; the criterion results themselves go "
                + "to the graph")
public class CriteriaVerificationService {

    /** The files the test-run block names, and the characters it may take a tenth of; the judge fits its own prompts. */
    static final int MAX_FILES = 25;
    @Value("${autobuilder.verification.file-budget-chars:120000}")
    private int fileBudgetChars = 120_000;

    private final CriteriaJudgementCapability judge;
    private final CapabilityRunner runner;
    private final AgentGraphService agentGraphService;

    public CriteriaVerificationService(CriteriaJudgementCapability judge, CapabilityRunner runner,
                                       AgentGraphService agentGraphService) {
        if (!judge.descriptor().contracts().contains(CriteriaJudgementCapability.CONTRACT)) {
            throw new IllegalArgumentException("Criteria judge " + judge.descriptor().reference()
                    + " does not answer the criteria judgement contract " + CriteriaJudgementCapability.CONTRACT);
        }
        this.judge = judge;
        this.runner = runner;
        this.agentGraphService = agentGraphService;
    }

    /** Why the project journal does not let the judge be asked, as after a revocation; empty when it does. */
    public Optional<String> withheld() {
        return runner.withheld(judge);
    }

    /**
     * T4-BS: structural wiring facts for the prompt — optional so the coverage consumer and the
     * lightweight tests run without it. When present, {@link #verifyCompletion} AND the per-subgoal
     * {@link #verifyAndRecord} give the checker concrete wiring facts (stub bodies, never-assigned
     * fields, missing persistence, throw-vs-mapping) instead of presence-matching over a flat blob.
     */
    @Setter
    @Autowired(required = false)
    private WiringFactsAnalyzer wiringFactsAnalyzer;

    /** T4-BP step 3: cumulative completion-verification LLM calls — surfaced so cost is measured, not guessed. */
    private final java.util.concurrent.atomic.AtomicInteger completionVerificationCalls = new java.util.concurrent.atomic.AtomicInteger();

    /**
     * Verifies the current subgoal's acceptance criteria against the current output files,
     * persists the per-criterion results to the graph, and returns the pass map
     * (criterion index → passed). Empty map when there is nothing to verify or on failure.
     */
    public Map<Integer, Boolean> verifyAndRecord(CycleContextData context, String subGoalId) {
        if (context == null) return Map.of();
        return verifyAndRecord(context, subGoalId,
                context.currentSubGoalCriteria(), context.currentSubGoalDescription());
    }

    /** As {@link #verifyAndRecord(CycleContextData, String)}, for a subgoal that closes on the answer: an attempt for it. */
    public Map<Integer, Boolean> verifyForPromotion(CycleContextData context, String subGoalId) {
        if (context == null) return Map.of();
        return verifyAndRecord(context, subGoalId, context.currentSubGoalCriteria(), context.currentSubGoalDescription(),
                CapabilityRunner.Scope.of(context));
    }

    /**
     * T2-EH: as {@link #verifyAndRecord(CycleContextData, String)} but with the criteria and
     * description supplied explicitly, so the convergence-stall verify-before-pause can verify
     * <i>every</i> active leaf subgoal against the current output — not only
     * {@code context.currentSubGoalId}. The shared project output is read from the context; only
     * the per-subgoal criteria/description differ.
     */
    public Map<Integer, Boolean> verifyAndRecord(CycleContextData context, String subGoalId,
                                                 List<String> criteria, String description) {
        return verifyAndRecord(context, subGoalId, criteria, description, null);
    }

    private Map<Integer, Boolean> verifyAndRecord(CycleContextData context, String subGoalId, List<String> criteria,
                                                  String description, CapabilityRunner.Scope scope) {
        if (context == null || subGoalId == null) return Map.of();
        if (criteria == null || criteria.isEmpty()) {
            // Criteria-less subgoal: the description itself is the only requirement statement
            // there is — verify it as a single feature. Without this, criteria-less goals can
            // neither be rescued at exhaustion nor confirmed on a completion belief (observed
            // 2026-06-11 22:55: "Create Member entity class" — Member.java on disk, no criteria,
            // and the completion belief had nothing to check against).
            if (description == null || description.isBlank()) {
                log.info("T4-BP-1: no criteria and no description on subgoal {} — nothing to verify", subGoalId);
                return Map.of();
            }
            criteria = List.of(description);
        }
        Map<String, String> output = context.previousOutput();
        if (output == null || output.isEmpty()) {
            log.info("T4-BP-1: no output files on context — skipping verification for {}", subGoalId);
            return Map.of();
        }

        // T4-BS (run 18, 2026-07-06): without the facts this consumer judged status-code
        // criteria from raw files and marked behaviour that exists as unmet ("422 when limit
        // exceeded" ✗ while its strictly-stronger sibling passed in the same answer) — the
        // banked ✗ then walled the subgoal and the root gave up on finished work. The
        // completion gate fixed this exact class by supplying wiring facts; same facts here.
        Assessment assessment = judge(description, criteria, output, wiringFacts(output), context.cycleName(), scope);
        // T2-FI: verdicts here are BANKED as the subgoal's truth, and callers read an answer without a "not met" as
        // every criterion met. So with a criterion not judged, only an answer that refuses is given; otherwise none is.
        if (!assessment.evidenceComplete() && !assessment.passMap().containsValue(Boolean.FALSE)) {
            log.warn("T2-FI: not banking criteria for {} -- not every one was judged ({})", subGoalId, assessment.gaps());
            return Map.of();
        }
        Map<Integer, Boolean> passMap = assessment.passMap();
        if (passMap.isEmpty()) return Map.of();
        // A claim with an authority other than a reading is answered by it, here as at the completion
        // edge: receiver-questions run 2026-09-26_22-44-36 walled a subgoal on three claims that nothing
        // was changed, which a model reading the source cannot confirm and the adoption manifest can.
        passMap = new java.util.LinkedHashMap<>(passMap);
        String goalText = (context.currentGoalDescription() == null ? "" : context.currentGoalDescription())
                + " " + (description == null ? "" : description);
        for (int i = 1; i <= criteria.size(); i++) {
            Boolean recorded = recordAnswer(criteria.get(i - 1), goalText);
            if (recorded != null) passMap.put(i, recorded);
        }

        recordToGraph(context, subGoalId, criteria, passMap);
        long passed = passMap.values().stream().filter(Boolean::booleanValue).count();
        log.info("T4-BP-1: verified {} criteria for {} against output — {} passed",
                passMap.size(), subGoalId, passed);
        return passMap;
    }

    /**
     * Reusable core: verifies a list of requirement statements against the given output files
     * in one LLM pass and returns the pass map (1-based feature index → satisfied). Empty map
     * on LLM failure or unparseable response — callers must treat empty as "no observation",
     * never as "failed". Consumers: the #NoDiff route above (T4-BP-1) and the T2-EA root
     * coverage gate (filters description-level gap candidates against actual code before
     * injecting subgoals).
     */
    public Map<Integer, Boolean> verifyFeatures(String subjectDescription, List<String> features,
                                                Map<String, String> outputFiles) {
        Assessment a = judge(subjectDescription, features, outputFiles, List.of(), "features", null);
        // T2-FI: a verdict on cropped evidence is not an observation. Empty is this method's own
        // contract for "nothing observed", and every caller already treats it that way, so an
        // incomplete view degrades to silence instead of arriving as a confident answer.
        return a.evidenceComplete() ? a.passMap() : Map.of();
    }

    /**
     * The judge's verdicts on {@code features}, with what the loop observed of the files. {@code scope} is what the
     * judgement is an attempt for; null when no goal closes on it.
     */
    private Assessment judge(String subject, List<String> features, Map<String, String> allFiles,
                             List<Section> observations, String cycle, CapabilityRunner.Scope scope) {
        if (features == null || features.isEmpty() || allFiles == null || allFiles.isEmpty()) return Assessment.none();
        Map<String, String> files = withoutDerivedTests(allFiles);
        List<Section> sections = new ArrayList<>(observations);
        int frozen = allFiles.size() - files.size();
        if (frozen > 0) {
            String note = frozen + " test file(s) written from the requirements' wording before the change are in the"
                    + " tree and not shown here; they run with the project's tests.";
            var last = sections.isEmpty() ? null : sections.removeLast();
            sections.add(last == null ? new Section("tests left out", note) : new Section(last.name(), last.text() + "\n" + note));
        }
        var request = new CriteriaJudgementCapability.Request(subject, features, files, sections, cycle);
        var asked = scope == null ? CapabilityRunner.unrecorded() : runner;
        var withheld = withheld();
        if (withheld.isPresent()) {
            log.warn("T4-ME: no criterion is judged: {}", withheld.get());
            return Assessment.none();
        }
        var result = asked.run(judge, request, scope == null ? new CapabilityRunner.Scope(cycle, List.of()) : scope,
                answer -> answer instanceof CriteriaJudgementCapability.Judged);
        return switch (result) {
            case CapabilityResult.Success<CriteriaJudgementCapability.Answer> success -> assessmentOf(success.output(), features.size());
            case CapabilityResult.Failure<CriteriaJudgementCapability.Answer> failure -> {
                log.warn("T4-ME: no criterion was judged: {}", failure.explanation());
                yield Assessment.none();
            }
        };
    }

    private static Assessment assessmentOf(CriteriaJudgementCapability.Answer answer, int asked) {
        if (!(answer instanceof CriteriaJudgementCapability.Judged judged)) return Assessment.none();
        Map<Integer, Boolean> passed = new LinkedHashMap<>();
        Map<Integer, List<String>> outside = new LinkedHashMap<>();
        List<String> open = new ArrayList<>();
        for (int i = 1; i <= asked; i++) {
            var verdict = i <= judged.verdicts().size() ? judged.verdicts().get(i - 1)
                    : new CriteriaJudgementCapability.NotJudged("the judge gave no verdict on it");
            switch (verdict) {
                case CriteriaJudgementCapability.Met met -> passed.put(i, true);
                case CriteriaJudgementCapability.NotMet notMet -> passed.put(i, false);
                case CriteriaJudgementCapability.OutsideTheFiles o -> outside.put(i, o.asksFor());
                case CriteriaJudgementCapability.NotJudged n -> open.add("criterion " + i + ": " + n.why());
            }
        }
        return new Assessment(passed, open.isEmpty(), String.join("; ", open), outside);
    }

    private List<Section> wiringFacts(Map<String, String> files) {
        String facts = wiringFactsAnalyzer == null ? null : wiringFactsAnalyzer.asPromptBlock(files);
        return facts == null || facts.isBlank() ? List.of() : List.of(new Section("wiring", facts));
    }

    /**
     * T2-FI: verdicts, plus whether the evidence they were formed on was whole.
     *
     * <p>Kept together deliberately. The two facts are only useful in combination — a pass means one
     * thing about a complete view of the code and something quite different about a cropped one, and
     * separating them is how the second fact went missing for as long as it did.
     */
    private record Assessment(Map<Integer, Boolean> passMap, boolean evidenceComplete, String gaps,
                              Map<Integer, List<String>> outsideTree) {
        static Assessment none() {
            return new Assessment(Map.of(), true, "", Map.of());
        }
    }

    /**
     * T4-BP step 3 — positive-corroboration completion gate. Re-verifies {@code requiredCriteria}
     * against the <i>current</i> output with one focused pass and returns a summary of the criteria
     * NOT positively confirmed (→ caller refuses completion and injects them as a work item), or
     * empty when every required criterion is confirmed.
     *
     * <p>Why this exists: closure trusted each subgoal's <i>banked</i> pass-status, which can be set
     * optimistically by score-based / #NoDiff promotion without verifying the final code. A hollow
     * artifact (stub bodies, uncomputed values) thus reached a false COMPLETED (2026-06-16) — the
     * coverage gate's leading "is this gap implemented?" framing over a flat blob false-positived.
     * This asks the inverse, criterion by criterion, against the code that actually exists now.
     *
     * <p>Cost (T4-BR): graph-backed per-criterion cache. Each criterion's result is stored as a
     * {@code CriterionResult} keyed by {@code (criterionKey, codeDigest)}, so a criterion judged
     * before at this exact code state is not re-verified — only the uncached criteria reach the LLM,
     * in one focused pass. Durable + inspectable (vs the former in-memory map) and the substrate for
     * incremental verification. Conservative on no observation — empty criteria, empty output, or total
     * LLM failure return empty (never block a run on a transient hiccup); only a parsed ✗ (or a
     * criterion the model omits) counts as unconfirmed.
     */
    /**
     * Tri-state completion-verification result: {@code answered=false} means the LLM gave
     * no usable answer — the completion edge must treat that as "defer this closure attempt",
     * never as an all-clear (2026-07-02 false completion #2: an unanswered check one gate
     * earlier collapsed into a pass and the root completed without one).
     */
    public record CompletionVerification(boolean answered, Optional<String> unconfirmed,
                                         List<String> unconfirmedCriteria, List<String> outsideTree) {
        public static CompletionVerification abstained() { return new CompletionVerification(false, Optional.empty(), List.of(), List.of()); }
        public static CompletionVerification allClear() { return allClear(List.of()); }
        /**
         * T6-T: every criterion confirmed except {@code outsideTree} -- criteria that ask only for files this tree does
         * not have, each named with what it asked for. No reading of this tree can answer them; the caller decides
         * whether that may close (empty: a plain all-clear).
         */
        public static CompletionVerification allClear(List<String> outsideTree) {
            return new CompletionVerification(true, Optional.empty(), List.of(), List.copyOf(outsideTree));
        }
        public static CompletionVerification blocked(String summary, List<String> unconfirmedCriteria) {
            return new CompletionVerification(true, Optional.of(summary), List.copyOf(unconfirmedCriteria), List.of());
        }
    }

    /** @param scope the goal that closes on the answer: a judge that has to be asked is asked as an attempt for it */
    public CompletionVerification verifyCompletion(CapabilityRunner.Scope scope, String rootDescription,
                                                   List<String> requiredCriteria, Map<String, String> outputFiles) {
        return verifyCompletion(scope, rootDescription, requiredCriteria, outputFiles, true);
    }

    /**
     * T6-T: the same check asked afresh, the cache of this code state left unread -- a second reading of criteria
     * refused again and again on an unchanged tree. Rule-extraction run 2026-10-19_12-46-09: one reading judged a
     * criterion unmet on whole and correct evidence, the verdict was cached for that tree, and every later check
     * repeated it without asking. A complete fresh verdict replaces the cached one.
     */
    public CompletionVerification verifySecondOpinion(CapabilityRunner.Scope scope, String rootDescription,
                                                      List<String> requiredCriteria, Map<String, String> outputFiles) {
        return verifyCompletion(scope, rootDescription, requiredCriteria, outputFiles, false);
    }

    private CompletionVerification verifyCompletion(CapabilityRunner.Scope scope, String rootDescription,
                                                    List<String> requiredCriteria, Map<String, String> outputFiles, boolean readCache) {
        if (requiredCriteria == null || requiredCriteria.isEmpty()
                || outputFiles == null || outputFiles.isEmpty()) {
            // Nothing to verify — a vacuous all-clear, not an abstain (preserves the
            // long-standing behaviour for criteria-less / output-less closures).
            return CompletionVerification.allClear();
        }
        // T4-CQ: the project's own test run, when it describes exactly this tree. Part of the cache
        // key: a verdict formed without it must not answer for a prompt that has it.
        String testRun = testRunEvidence(outputFiles);
        String codeDigest = digestOf(outputFiles) + (testRun == null ? "" : ":tests=" + Integer.toHexString(testRun.hashCode()));

        // T4-BR: consult the graph for results already recorded at this exact code state.
        Map<String, Boolean> cachedByKey;
        if (!readCache) {
            cachedByKey = Map.of();
        } else try {
            Set<String> keys = new LinkedHashSet<>();
            for (String c : requiredCriteria) keys.add(CriterionResultEntity.keyOf(c));
            Map<String, Boolean> found = agentGraphService.findCriterionResults(keys, codeDigest);
            cachedByKey = found != null ? found : Map.of();
        } catch (Exception e) {
            log.debug("T4-BR: result lookup failed ({}) — verifying all criteria", e.getMessage());
            cachedByKey = Map.of();
        }

        // T6-T: record first -- a claim the test run of this tree or the changes since adoption answer is never
        // put to a model at all. Before, every criterion went to the reading and the record overrode it after;
        // a proven "every test in X passes" still sat in a prompt that could not fit, and its cropping deferred
        // a closure the record had already settled (run 2026-10-06_11-50-45).
        Map<String, Boolean> recordedByCriterion = new java.util.HashMap<>();
        java.util.Set<String> testClaimsWithoutRun = new java.util.HashSet<>();
        boolean testRunAvailable = testRunGate == null || !testRunGate.isLive() || testRunGate.freshReport().isPresent();
        for (String c : requiredCriteria) {
            Boolean recorded = recordAnswer(c, rootDescription, outputFiles);
            if (recorded != null) recordedByCriterion.put(c, recorded);
            // T6-T: a test claim is answered by the test run or not at all. With the gate live and no report of
            // this tree (the run hung, or never ran), a reading would only predict -- the archive replay of
            // 2026-10-06 saw a model confirm "ParameterizedCaseInputTest passes" on a tree whose suite hangs.
            else if (!testRunAvailable && com.walpro.autobuilder.build.TestRunClaims.isClaim(c)) testClaimsWithoutRun.add(c);
        }
        // Verify only the criteria with no cached result at this code state, and no record answering them.
        List<String> uncached = new ArrayList<>();
        for (String c : requiredCriteria) {
            if (!cachedByKey.containsKey(CriterionResultEntity.keyOf(c)) && !recordedByCriterion.containsKey(c)
                    && !testClaimsWithoutRun.contains(c)) uncached.add(c);
        }
        Map<String, Boolean> freshByCriterion = new java.util.HashMap<>();
        Map<String, List<String>> outsideByCriterion = new LinkedHashMap<>();
        boolean evidenceComplete = true;
        String evidenceGaps = "";
        if (uncached.isEmpty()) {
            log.info("T4-BP-3: completion verification answered by the cache and the record -- no LLM call ({} criteria)",
                    requiredCriteria.size());
        } else {
            // T4-BS: give the verifier concrete wiring facts for THIS code state alongside the files.
            List<Section> observations = new ArrayList<>(wiringFacts(outputFiles));
            if (testRun != null) observations.add(new Section("tests", testRun));
            Assessment assessment = judge(rootDescription, uncached, outputFiles, observations, scope.cycle(), scope);
            Map<Integer, Boolean> passMap = assessment.passMap();
            evidenceComplete = assessment.evidenceComplete();
            evidenceGaps = assessment.gaps();
            assessment.outsideTree().forEach((i, asked) -> outsideByCriterion.put(uncached.get(i - 1), asked));
            int n = completionVerificationCalls.incrementAndGet();
            log.info("T4-BP-3: completion verification LLM call #{} this run ({} verified, {} cached, {} output files, evidence={})",
                    n, uncached.size(), requiredCriteria.size() - uncached.size(), outputFiles.size(),
                    evidenceComplete ? "complete" : "INCOMPLETE");
            if (passMap.isEmpty() && outsideByCriterion.isEmpty()) {
                // No answer (LLM failure / unparseable). Previously an all-clear ("no observation
                // is never treated as failure") — after false completion #2 the completion edge
                // distinguishes abstain from pass: the caller defers the closure attempt.
                return CompletionVerification.abstained();
            }
            // T2-FI: a verdict formed on cropped evidence must not become the cache's answer for
            // this code state. Caching it would let one incomplete prompt speak for every later
            // closure at the same digest, long after the file that was cut has been forgotten.
            if (evidenceComplete) {
                // Outside-tree criteria are absent from passMap, so they stay uncached: no verdict was formed on them.
                recordCompletionResults(uncached, passMap, codeDigest);
            } else {
                log.warn("T2-FI: not caching {} completion verdict(s) — they were formed on incomplete evidence ({})",
                        passMap.size(), evidenceGaps);
            }
            for (int i = 0; i < uncached.size(); i++) {
                Boolean v = passMap.get(i + 1);
                if (v != null || evidenceComplete) freshByCriterion.put(uncached.get(i), Boolean.TRUE.equals(v));
            }
        }

        // Combine cached + fresh; false ⇒ unconfirmed. Absent ⇒ unconfirmed when the evidence was whole (the model
        // omitted it), and unanswered when it was not (T6-T: a criterion the decentralized pass could not settle on
        // whole files defers the closure rather than raising a work item about code nobody judged).
        List<String> unconfirmed = new ArrayList<>();
        List<String> unanswered = new ArrayList<>();
        List<String> outside = new ArrayList<>();
        for (String c : requiredCriteria) {
            if (outsideByCriterion.containsKey(c) && !recordedByCriterion.containsKey(c)
                    && !cachedByKey.containsKey(CriterionResultEntity.keyOf(c))) {
                outside.add(c + " (asks for " + String.join(", ", outsideByCriterion.get(c)) + ", which this tree does not have)");
                continue;
            }
            Boolean ok = cachedByKey.containsKey(CriterionResultEntity.keyOf(c))
                    ? cachedByKey.get(CriterionResultEntity.keyOf(c))
                    : freshByCriterion.get(c);
            Boolean recorded = recordedByCriterion.get(c);
            if (recorded != null) ok = recorded;
            if (ok == null && (!evidenceComplete || testClaimsWithoutRun.contains(c))) unanswered.add(c);
            else if (ok == null || !ok) unconfirmed.add(c);
        }
        if (unconfirmed.isEmpty() && !unanswered.isEmpty()) {
            log.warn("T4-BP-3 / T2-FI: {} criterion(s) got no verdict on whole files or from a test run ({}) -- deferring"
                    + " this closure attempt", unanswered.size(), testClaimsWithoutRun.isEmpty() ? evidenceGaps
                    : "no test run of this tree for " + testClaimsWithoutRun);
            return CompletionVerification.abstained();
        }
        if (unconfirmed.isEmpty()) {
            // T2-FI: THE ASYMMETRY IS THE WHOLE POINT, and it is deliberate rather than uniform.
            //
            // An all-clear on cropped evidence closes the root, and closing on a requirement nobody
            // checked is the worst outcome this system has — it produced the 2026-09-11 false
            // completion, where the method computing the value sat in the 66 lines the prompt cut.
            // So an all-clear demands a complete view and otherwise defers, which is a delay.
            //
            // A BLOCKED verdict is left alone. Its cost is the loop working a criterion that may
            // already be met — wasted cycles, recoverable. Refusing both directions equally would
            // trade a rare severe failure for a frequent mild one, and the frequent one is what
            // walls a run ([[project-completion-edge-gates]]: absence of evidence is not a pass,
            // and it is not a failure either).
            if (!evidenceComplete) {
                log.warn("T4-BP-3 / T2-FI: every criterion came back confirmed, but the prompt did "
                        + "not carry all the evidence ({}) — deferring this closure attempt rather "
                        + "than completing on an unexamined requirement", evidenceGaps);
                return CompletionVerification.abstained();
            }
            return CompletionVerification.allClear(outside);
        }
        String head = unconfirmed.stream().limit(5).reduce((a, b) -> a + "; " + b).orElse("");
        String tail = unconfirmed.size() > 5 ? " …and " + (unconfirmed.size() - 5) + " more" : "";
        return CompletionVerification.blocked(
                unconfirmed.size() + " acceptance criterion(s) not confirmed in the current code: " + head + tail,
                unconfirmed);
    }

    /** T4-CQ: optional -- absent, the verifier reads source only, as before. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.build.TestRunGate testRunGate;

    /**
     * T4-EC: the record's answer to {@code criterion} -- the test run of this tree, the changes since adoption, the
     * declarations as adopted -- or null when no record answers it and only a reading could. The same answer the
     * completion check takes before asking a model; a project merge asks it of every criterion its parents carried.
     */
    public Boolean structuralAnswer(String criterion, String goalText, Map<String, String> files) {
        return recordAnswer(criterion, goalText, files);
    }

    /**
     * T4-EC: a model's verdicts on {@code criteria} against {@code files}, with this tree's test run in the prompt as
     * the completion check gives it. 1-based index to met; empty when the evidence did not fit or the model gave no
     * usable answer -- no observation, never a failure. Nothing is cached.
     */
    public Map<Integer, Boolean> verifyWithTestRun(String subject, List<String> criteria, Map<String, String> files) {
        if (criteria == null || criteria.isEmpty() || files == null || files.isEmpty()) return Map.of();
        String testRun = testRunEvidence(files);
        Assessment a = judge(subject, criteria, files, testRun == null ? List.of() : List.of(new Section("tests", testRun)),
                "project-input", null);
        return a.evidenceComplete() ? a.passMap() : Map.of();
    }

    /**
     * T6-U: the files without the accepted tests written from the requirements' wording. They are the test gate's --
     * frozen, run with the suite -- and a reading of them answers nothing; shown, they took the file budget: field112's
     * edit-hunks tree held about 130 of them, every closure check cropped the sources and README out and got no
     * verdict, and a run at 11/11 deferred completion to its deadline (2026-10-27).
     */
    Map<String, String> withoutDerivedTests(Map<String, String> files) {
        if (fileService == null) return files;
        java.util.Set<String> frozen = new java.util.HashSet<>();
        for (var e : com.walpro.autobuilder.structure.DerivedTestsFile.read(fileService)) {
            if (e.accepted() && e.path() != null) frozen.add(e.path().replace('\\', '/'));
        }
        if (frozen.isEmpty()) return files;
        Map<String, String> out = new LinkedHashMap<>();
        files.forEach((path, text) -> { if (!frozen.contains(path.replace('\\', '/'))) out.put(path, text); });
        return out;
    }

    /** T4-EC: the text of the tree's files as adopted, where recorded ({@code ProtectedPaths.BASELINE_DIR}); optional. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.platform.FileService fileService;

    private Map<String, String> adoptedText() {
        String dir = com.walpro.autobuilder.build.ProtectedPaths.BASELINE_DIR;
        Map<String, String> out = new LinkedHashMap<>();
        try {
            if (fileService == null || !fileService.exists(dir)) return out;
            for (String rel : fileService.listAllRelativeFilePathsUnder(dir)) out.put(rel, fileService.readString(dir + "/" + rel));
        } catch (Exception e) {
            log.debug("T4-EC: adopted text unreadable: {}", e.getMessage());
        }
        return out;
    }

    /** T6-U: what the operator declared may not change -- the boundary a no-change claim is answered by; optional. */
    @Autowired(required = false)
    private com.walpro.autobuilder.build.ProtectedPaths protectedPaths;

    /** T4-DK: what changed since adoption, for claims that something was not changed; optional. */
    @Autowired(required = false)
    private com.walpro.autobuilder.structure.AdoptionManifest adoptionManifest;

    /**
     * One home for the claims a reading is not the authority for -- whole claims only: that tests pass (the
     * test run of exactly this tree, {@code TestRunClaims}) and that nothing was changed (the changes since
     * adoption, {@code UnchangedClaims}). The user's decision 2026-10-02, "record first": the record's answer
     * stands over a reading's EITHER way -- before, it could only rescue a "not met", so a reading's wrong
     * "met" on "No file under src/test is changed" was never checked (receiver-questions, field21: the
     * record was consulted 0 times in three runs). TRUE proven, FALSE contradicted, null no record answers.
     */
    Boolean recordAnswer(String criterion, String goalText) {
        return recordAnswer(criterion, goalText, null);
    }

    /**
     * As {@link #recordAnswer(String, String)}, and with the tree in hand, claims about one named file the tree can
     * contradict ({@code ChangeClaims}): "X is modified ..." when X was not changed since adoption, "X includes
     * '...'" when X's text has no such thing. Only ever a contradiction there; a met claim still goes to a reading.
     */
    Boolean recordAnswer(String criterion, String goalText, Map<String, String> files) {
        Boolean answered = recordAnswerFromRuns(criterion, goalText);
        if (answered != null || files == null) return answered;
        Boolean signatures = com.walpro.autobuilder.build.SignatureClaims.answer(criterion, adoptedText(), files);
        if (signatures != null) {
            log.info("T4-EC: [{}] {} by the class's declarations as adopted and now, not by a reading",
                    criterion, signatures ? "confirmed" : "contradicted");
            return signatures;
        }
        var changes = adoptionManifest == null ? null : adoptionManifest.changes().orElse(null);
        Boolean contradicted = com.walpro.autobuilder.build.ChangeClaims.answer(criterion, changes, files);
        if (contradicted != null) {
            log.info("T6-T: [{}] contradicted by the tree itself (the changes since adoption, the file's text), not by a reading",
                    criterion);
        }
        return contradicted;
    }

    private Boolean recordAnswerFromRuns(String criterion, String goalText) {
        var report = testRunGate == null ? java.util.Optional.<com.walpro.autobuilder.run.build.TestRunReport>empty()
                : testRunGate.freshReport();
        if (report.isPresent()) {
            Boolean tests = com.walpro.autobuilder.build.TestRunClaims.answer(criterion, report.get());
            if (tests != null) {
                log.info("T4-CQ: [{}] {} by the project's test run of this tree ({} run, {} failed), not by a reading",
                        criterion, tests ? "confirmed" : "contradicted", report.get().run(),
                        report.get().failures() + report.get().errors());
                return tests;
            }
        }
        var changes = adoptionManifest == null ? java.util.Optional.<com.walpro.autobuilder.structure.AdoptionManifest.Changes>empty()
                : adoptionManifest.changes();
        if (report.isPresent()) {
            Boolean guard = com.walpro.autobuilder.build.TestRunClaims.answerGuard(criterion, report.get(), changes.orElse(null));
            Boolean compiles = guard != null ? null : com.walpro.autobuilder.build.BuildClaims.answer(criterion, report.get());
            Boolean answer = guard != null ? guard : compiles;
            if (answer != null) {
                log.info("T4-EC: [{}] {} by the project's test run of this tree{}, not by a reading", criterion,
                        answer ? "confirmed" : "contradicted", guard != null ? " and the changes since adoption" : "");
                return answer;
            }
        }
        if (changes.isPresent()) {
            Boolean unchanged = com.walpro.autobuilder.build.UnchangedClaims.answer(criterion, changes.get(), goalText,
                    protectedPaths == null ? null : protectedPaths.boundary());
            if (unchanged != null) {
                log.info("T4-DK: [{}] {} by the changes since adoption ({} modified, {} added, {} removed), not by a reading",
                        criterion, unchanged ? "confirmed" : "contradicted", changes.get().modified().size(),
                        changes.get().added().size(), changes.get().removed().size());
                return unchanged;
            }
        }
        return null;
    }

    /**
     * The test-run block for the files this prompt will show, or null when there is no report of
     * this exact tree. Its budget is a tenth of the prompt's file budget, so the block scales with
     * the prompt rather than with the suite.
     */
    private String testRunEvidence(Map<String, String> outputFiles) {
        if (testRunGate == null) return null;
        var report = testRunGate.freshReport();
        if (report.isEmpty()) return null;
        List<String> shown = outputFiles.keySet().stream().limit(MAX_FILES).toList();
        int budget = fileBudgetChars > 0 ? fileBudgetChars / 10 : 8_000;
        return com.walpro.autobuilder.build.TestRunPromptBlock.render(report.get(), shown, budget);
    }

    /** T4-BR: persist the freshly-verified results as the graph-backed cache (keyed criterionKey+digest). */
    private void recordCompletionResults(List<String> criteria, Map<Integer, Boolean> passMap, String codeDigest) {
        List<CriterionResultEntity> results = new ArrayList<>();
        for (int i = 0; i < criteria.size(); i++) {
            Boolean p = passMap.get(i + 1);
            if (p == null) continue; // model omitted this line — leave uncached so it is re-verified
            results.add(new CriterionResultEntity(
                    "completion-verify", i + 1, criteria.get(i), p, "completion-edge", null, codeDigest));
        }
        if (results.isEmpty()) return;
        try {
            agentGraphService.recordCompletionResults(results);
        } catch (Exception e) {
            log.warn("T4-BR: persisting completion results failed: {}", e.getMessage());
        }
    }

    /** Stable digest of the output the criteria are judged against (the code state). */
    private static String digestOf(Map<String, String> output) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            output.entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .forEach(e -> md.update(("F:" + e.getKey() + "=" + e.getValue() + "\n")
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            return java.util.HexFormat.of().formatHex(md.digest());
        } catch (Exception e) {
            return java.util.UUID.randomUUID().toString(); // unique ⇒ cache miss; correctness over efficiency
        }
    }

    /** Completion-verification LLM calls so far this run. */
    public int completionVerificationCallCount() {
        return completionVerificationCalls.get();
    }

    /** Resets the per-run call counter (called on system reset). The result cache is graph-backed (T4-BR). */
    public void resetCostMetrics() {
        completionVerificationCalls.set(0);
    }

    private void recordToGraph(CycleContextData context, String subGoalId,
                               List<String> criteria, Map<Integer, Boolean> passMap) {
        String actionId = "noDiff-verify-" + (context.cycleName() != null ? context.cycleName() : "unknown");
        List<CriterionResultEntity> results = new ArrayList<>(passMap.size());
        for (Map.Entry<Integer, Boolean> e : passMap.entrySet()) {
            String text = e.getKey() - 1 < criteria.size() ? criteria.get(e.getKey() - 1) : "";
            results.add(new CriterionResultEntity(
                    actionId, e.getKey(), text, e.getValue(), context.cycleName(), subGoalId));
        }
        try {
            agentGraphService.linkCriterionResults(results);
        } catch (Exception e) {
            log.warn("T4-BP-1: graph persistence of verification results failed: {}", e.getMessage());
        }
    }
}
