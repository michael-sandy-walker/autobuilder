package com.walpro.autobuilder.agent.evolution;

import com.walpro.autobuilder.capability.api.CandidateCapability;
import com.walpro.autobuilder.core.build.BlockerTypes;
import com.walpro.autobuilder.core.build.DependencyApi;
import com.walpro.autobuilder.core.build.ObservedBehaviour;
import com.walpro.autobuilder.core.build.TestRunGate;
import com.walpro.autobuilder.core.grounding.SymbolGroundingService;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.protocol.PromptTokenBudget;
import com.walpro.autobuilder.protocol.evolution.EvolutionProtocolContract;
import com.walpro.autobuilder.protocol.evolution.ServedPrefixPromptBlock;
import com.walpro.autobuilder.protocol.evolution.SubgoalSourcePromptBlock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The host's side of evolution: what the loop observed, read from the cycle and the project and rendered as the
 * evidence sections of a {@link CandidateCapability.Request}. A provider never sees the cycle state itself.
 * Preparing the request may run the project's tests (T6-T), so a candidate is compared with the tree's test state.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EvolutionBriefing {

    private final SymbolGroundingService groundingService;
    private final PromptTokenBudget promptTokenBudget;

    /** T6-T: the test gate and the goal tree, to state the test gate's work item as of now; optional in narrow tests. */
    @Autowired(required = false)
    private ObjectProvider<TestRunGate> testRunGate;
    @Autowired(required = false)
    private ObjectProvider<GoalPlannerService> goalPlannerService;
    @Autowired(required = false)
    private ObjectProvider<com.walpro.autobuilder.goal.DeclaredTestSuite> declaredTestSuite;

    /** T4-CQ: reads the served prefix from the tree; absent in narrow unit tests. */
    @Autowired(required = false)
    private com.walpro.autobuilder.core.coldread.ColdReadService coldReadService;

    /** T4-CQ: operator-declared paths no writer may touch; optional in narrow tests. */
    @Autowired(required = false)
    private com.walpro.autobuilder.core.build.ProtectedPaths protectedPaths;

    /** T4-FL: what an adopted tree was when adopted; absent for a project the loop writes itself. */
    @Autowired(required = false)
    private com.walpro.autobuilder.core.build.AdoptionManifest adoptionManifest;

    /** T4-CQ: values the code was observed to return, named in the prompt; optional in narrow tests. */
    @Autowired(required = false)
    private ObservedBehaviour observedBehaviour;

    /** T4-EA: the target's briefing, when it carries one; optional in narrow tests. */
    @Autowired(required = false)
    private com.walpro.autobuilder.core.briefing.BriefingSource briefingSource;

    /** T4-DY: answers to what kept failing, asked before this prompt is built; optional in narrow tests. */
    @Autowired(required = false)
    private com.walpro.autobuilder.core.stuck.StuckLayer stuckLayer;

    /** T4-DY: the project's classpath, for the dependency-API block; optional in narrow tests. */
    @Autowired(required = false)
    private com.walpro.autobuilder.core.stuck.ProjectTypeAuthority projectTypeAuthority;

    /** T6-T: what the brake holds; optional in narrow tests. */
    @Autowired(required = false)
    private RewriteBrake rewriteBrake;

    /** T4-DY slice B's replay switch: the subgoal source block, on unless a replay takes it away. */
    @Value("${autobuilder.evolution.subgoal-source-block:true}")
    void setSubgoalSourceBlock(boolean on) {
        SubgoalSourcePromptBlock.setEnabled(on);
    }

    /** The request for this cycle's evolution; the joined evidence sections are the model's user prompt. */
    public CandidateCapability.Request brief(CycleContextData context, boolean divergent) {
        // T1-EM: re-ground [UNDEFINED]/[NOT YET PRESENT] markers in goal descriptions against
        // current output state before rendering -- same pattern as PlannerLLMAdapter /
        // AnalysisLLMAdapter. Without this, the evolution prompt can carry stale markers and
        // encourage re-creating files that already exist on disk.
        CycleContextData refreshed = withTestRunNow(groundingService.refreshGoalAnnotations(context));
        List<CandidateCapability.Section> sections = new ArrayList<>();
        Predicate<String> isProtected = protectedPaths == null ? path -> false : protectedPaths::isProtected;
        var gate = testRunGate == null ? null : testRunGate.getIfAvailable();
        boolean treeTestsRan = gate != null && gate.treeTests() == TestRunGate.TreeTests.RAN;
        add(sections, "work", EvolutionProtocolContract.getUserPrompt(refreshed, refreshed.evaluationInterpretation(),
                divergent, promptTokenBudget.promptHeadroomTokens(), isProtected, treeTestsRan,
                stuckLayer == null ? Map.of() : stuckLayer.failingPath(), unchangedSinceAdoption()));
        // T4-CQ: the paths the operator protected, and every write refused since the last prompt --
        // a refusal the model never hears about is a move it will make again.
        if (protectedPaths != null) add(sections, "protected-paths", protectedPaths.promptBlock());
        // T4-DY: a failure that kept repeating is a question about the code; its answer, read from the
        // sources now, is in the move it is about.
        if (stuckLayer != null) {
            add(sections, "stuck-answers", stuckLayer.promptBlock(refreshed, remaining(sections) / 2));
        }
        // T4-DY: the API of the dependencies this work uses, read from the project's jars, before the model writes.
        if (projectTypeAuthority != null && refreshed.outputPath() != null) {
            var classpath = projectTypeAuthority.classpath(Path.of(refreshed.outputPath()));
            if (classpath.isPresent()) {
                List<String> sources = DependencyApi.sourcesNeeded(refreshed.previousOutput(),
                        stuckLayer == null ? Map.of() : stuckLayer.lastFailedChange(), isProtected);
                add(sections, "dependency-api", DependencyApi.block(sources,
                        refreshed.currentGoalDescription() + "\n" + refreshed.currentSubGoalDescription(),
                        classpath.get().jars(), classpath.get().loader(), remaining(sections) / 2));
            }
        }
        // T4-EA: the parts of the target's briefing this subgoal is about -- background, not requirements.
        if (briefingSource != null) {
            add(sections, "briefing", briefingSource.block(
                    com.walpro.autobuilder.core.briefing.BriefingSource.aboutOf(refreshed), remaining(sections)));
        }
        // T4-CQ: what the code was seen to return, for as long as that code is unchanged.
        if (observedBehaviour != null && refreshed.outputPath() != null) {
            add(sections, "observed-behaviour", observedBehaviour.promptBlock(
                    ObservedBehaviour.mainDigestOnDisk(Path.of(refreshed.outputPath()))));
        }
        // T4-CQ: where the routes are really answered, when the tree's own configuration says.
        String served = ServedPrefixPromptBlock.render(servedPrefixOf(refreshed));
        if (served != null) add(sections, "served-prefix", served + "\n");
        // T6-T: a file rewritten whole to no effect on the failing tests is changed by edits next (RewriteBrake).
        add(sections, "edits-first", editsFirstBlock(refreshed));

        boolean retry = refreshed.rejectionFeedback() != null && !refreshed.rejectionFeedback().isEmpty();
        Map<String, String> files = new java.util.HashMap<>();
        if (refreshed.previousOutput() != null) {
            refreshed.previousOutput().forEach((path, content) -> { if (path != null && content != null) files.put(path, content); });
        }
        return new CandidateCapability.Request(refreshed.currentSubGoalDescription() != null
                ? refreshed.currentSubGoalDescription() : refreshed.currentGoalDescription(),
                refreshed.currentSubGoalCriteria() == null ? List.of() : refreshed.currentSubGoalCriteria(),
                files, Set.of(), divergent, sections, refreshed.cycleName(), refreshed.outputPath(), retry);
    }

    /** The user prompt the sections make: each one after the first follows a blank line. */
    public static String prompt(List<CandidateCapability.Section> sections) {
        StringBuilder text = new StringBuilder();
        for (var section : sections) {
            if (!text.isEmpty()) text.append("\n\n");
            text.append(section.text());
        }
        return text.toString();
    }

    private static void add(List<CandidateCapability.Section> sections, String name, String text) {
        if (text != null) sections.add(new CandidateCapability.Section(name, text));
    }

    private int remaining(List<CandidateCapability.Section> sections) {
        return Math.max(0, promptTokenBudget.promptHeadroomTokens() - PromptTokenBudget.estimateTokens(prompt(sections)));
    }

    private CycleContextData withTestRunNow(CycleContextData ctx) {
        var gate = testRunGate == null ? null : testRunGate.getIfAvailable();
        var goals = goalPlannerService == null ? null : goalPlannerService.getIfAvailable();
        if (gate == null || goals == null) return ctx;
        String spec = goals.specification();
        boolean required = spec != null && TestRunGate.specRequiresTests(spec);
        boolean[] ran = {false};
        CycleContextData out = TestWorkItemNow.restate(ctx,
                id -> goals.getGoalMetadataString(id, BlockerTypes.ORIGINATING_GATE_KEY),
                () -> {
                    ran[0] = true;
                    return gate.runOnTree(ctx.cycleName() + "-evolution-tests", required);
                });
        // T6-T: on a declared suite the tree's test state is the baseline every candidate is compared with
        // (TestRegressionHeuristic, the test-progress acceptance); while it is unknown -- at the start, after a
        // merge with no test run -- the tree is run once, before any candidate is on disk.
        var declared = declaredTestSuite == null ? null : declaredTestSuite.getIfAvailable();
        if (!ran[0] && declared != null && declared.isDeclared() && gate.isLive()
                && gate.treeTests() == TestRunGate.TreeTests.UNKNOWN) {
            try {
                gate.runOnTree(ctx.cycleName() + "-tree-tests", required);
            } catch (RuntimeException e) {
                log.debug("T6-T: the tree's test run could not be made: {}", e.getMessage());
            }
        }
        return out;
    }

    private String servedPrefixOf(CycleContextData ctx) {
        if (coldReadService == null || ctx == null || ctx.outputPath() == null) return null;
        try {
            return coldReadService.servedPrefix(Path.of(ctx.outputPath())).orElse(null);
        } catch (RuntimeException e) {
            return null; // a prompt is never withheld over a fact that could not be read
        }
    }

    /**
     * T4-FL: the files of an adopted tree that nothing has changed since adoption -- words in them are not evidence that
     * the work asked for is done, since they were there before it was asked. Nothing for a tree the loop wrote itself.
     */
    Predicate<String> unchangedSinceAdoption() {
        if (adoptionManifest == null) return path -> false;
        var changes = adoptionManifest.changes();
        if (changes.isEmpty()) return path -> false;
        Set<String> touched = new HashSet<>(changes.get().changedOrAdded());
        Set<String> adopted = adoptionManifest.adoptedPaths();
        return path -> {
            String p = path.replace('\\', '/');
            return adopted.contains(p) && !touched.contains(p);
        };
    }

    /** T6-T: the prompt block for the files {@link RewriteBrake} holds that this tree has; null when none. */
    private String editsFirstBlock(CycleContextData ctx) {
        if (rewriteBrake == null) return null;
        Map<String, String> tree = ctx == null || ctx.previousOutput() == null ? Map.of() : ctx.previousOutput();
        List<String> held = rewriteBrake.held().stream().filter(tree::containsKey).sorted().toList();
        if (held.isEmpty()) return null;
        StringBuilder sb = new StringBuilder("--- CHANGE THESE FILES BY EDITS ---\n")
                .append("The last new version of each of these files replaced much of it and left the failing tests as"
                        + " they were. Change them with edit blocks this time, in the parts the failing tests run through;"
                        + " a version that replaces much of one again is asked again, until a change to it makes the"
                        + " tests better:\n");
        for (String path : held) {
            String name = path.substring(path.lastIndexOf('/') + 1).replace(".java", "");
            List<String> methods = stuckLayer == null ? List.of() : stuckLayer.methodsOnFailingPath(name);
            sb.append("  - ").append(path)
                    .append(methods.isEmpty() ? "" : " -- the failing tests run through " + String.join("(), ", methods) + "()")
                    .append('\n');
        }
        return sb.toString().stripTrailing();
    }
}
