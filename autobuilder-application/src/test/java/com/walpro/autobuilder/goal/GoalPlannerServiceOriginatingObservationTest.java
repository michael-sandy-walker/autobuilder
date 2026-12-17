package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.testsupport.Progression;

import com.walpro.autobuilder.testsupport.PlannerJournals;

import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.run.build.BlockerTypes;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.graph.goal.GoalGraphService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;
import com.walpro.autobuilder.run.goal.ClaimRefutation;
import com.walpro.autobuilder.build.ClosureClaimVerifier;
/**
 * T2-ET: a work item the boot gate raised may not be closed by a score while the gate still
 * observes the defect it was raised for.
 *
 * <p>The shape measured across the September archive: the item declares no acceptance criteria,
 * so the T4-CU check abstained and a model score closed it; the self-check then declined to
 * re-raise a finding identical to its last one, and the defect was lost for the rest of the run.
 */
@ExtendWith(MockitoExtension.class)
class GoalPlannerServiceOriginatingObservationTest {

    @Mock private FileService fileService;
    @Mock private GoalGraphService goalGraphService;
    @Mock private GoalPlannerConfigProperties goalPlannerConfig;

    private static final String DEFECT = "the widget exits at startup (exit 1) - no launcher declared";
    private static final String QUOTED = "RUN frob --count returns exit 3";

    private GoalPlannerService service;
    private GoalEntity leaf;
    private final List<String> observedAsked = new ArrayList<>();
    private final List<List<String>> criteriaAsked = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        lenient().doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).markCompleted(anyString());

        service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        leaf = new GoalEntity("A", DEFECT, "coverage-retro", GoalType.SUBGOAL, "G");
        leaf.setStatus(GoalStatus.ACTIVE);
        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put("G", root);
        goalMap.put("A", leaf);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");
        com.walpro.autobuilder.testsupport.PlannerPointer.point(service, "A");
    }

    private void stamp(String claim) {
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(leaf, com.walpro.autobuilder.run.goal.LegacyGoalDefinition.ORIGINATING_GATE, BlockerTypes.GATE_BOOT);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(leaf, com.walpro.autobuilder.run.goal.LegacyGoalDefinition.CLAIM, claim);
    }

    /** Reproduces or not as told, and records which question it was asked. */
    private void withVerifier(boolean reproduces) {
        service.setClosureClaimVerifier(new ClosureClaimVerifier() {
            @Override
            public Optional<ClaimRefutation> refute(String goalId, List<String> criteria, String spec) {
                criteriaAsked.add(criteria);
                return reproduces ? Optional.of(new ClaimRefutation("still refuted", criteria)) : Optional.empty();
            }

            @Override
            public DefectRecheck recheckObservedDefect(String goalId, String defect, String spec) {
                observedAsked.add(defect);
                return reproduces ? new DefectRecheck(Optional.of(ClaimRefutation.unattributed(defect)), false)
                        : DefectRecheck.unobserved();
            }
        });
    }

    @Test
    void aWholeArtifactItemStaysActiveWhileItsDefectIsStillObserved() {
        stamp(BlockerTypes.CLAIM_SERVES);
        withVerifier(true);

        Progression.of(service).transitionGoal("A", GoalStatus.COMPLETED, "fulfilled (score=0.80): score-based closure");

        assertThat(service.getGoalById("A").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(observedAsked).as("asked about the item's own defect").containsExactly(DEFECT);
    }

    @Test
    void aWholeArtifactItemClosesOnceItsDefectIsNoLongerObserved() {
        stamp(BlockerTypes.CLAIM_SERVES);
        withVerifier(false);

        Progression.of(service).transitionGoal("A", GoalStatus.COMPLETED, "fulfilled (score=0.80): score-based closure");

        assertThat(service.getGoalById("A").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void aCriterionItemHasTheCriteriaItQuotesProbedAgain() {
        stamp(BlockerTypes.CLAIM_CRITERION);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(leaf, com.walpro.autobuilder.run.goal.LegacyGoalDefinition.CLAIMED_CRITERIA, List.of(QUOTED));
        withVerifier(true);

        // The promotion path: the one that injects a repair item for an attributed refusal.
        Progression.of(service).promoteCurrentSubGoal();

        assertThat(service.getGoalById("A").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(criteriaAsked).containsExactly(List.of(QUOTED));
        @SuppressWarnings("unchecked")
        Map<String, GoalEntity> goals = com.walpro.autobuilder.testsupport.PlannerTree.goals(service);
        assertThat(goals).as("the refused item stays the work - no twin repair item").containsOnlyKeys("G", "A");
    }

    @Test
    void anItemNoGateRaisedIsNotAskedAboutAnObservation() {
        withVerifier(true);

        Progression.of(service).transitionGoal("A", GoalStatus.COMPLETED, "fulfilled (score=0.80): score-based closure");

        assertThat(observedAsked).isEmpty();
        assertThat(service.getGoalById("A").getStatus())
                .as("no criteria and no stamp - the ordinary path, unchanged")
                .isEqualTo(GoalStatus.COMPLETED);
    }

    // ── T4-DW: the archive-entry-point claim votes with the build config and the jar ─────────

    private void withPackageGate(boolean entryPointDeclared) {
        com.walpro.autobuilder.build.PackageGate gate =
                org.mockito.Mockito.mock(com.walpro.autobuilder.build.PackageGate.class);
        lenient().when(gate.archiveEntryPointDeclared()).thenReturn(entryPointDeclared);
        // The closure check reads the gate's observation: packaging passes here (T1-IE).
        lenient().when(gate.observePackageable(org.mockito.ArgumentMatchers.any())).thenReturn(
                new com.walpro.autobuilder.build.PackageGate.PackageObservation(
                        com.walpro.autobuilder.run.build.BuildResult.COMPILE_OK, java.util.Optional.empty(), false));
        ReflectionTestUtils.setField(service, "packageGate", gate);
    }

    @Test
    void anArchiveEntryPointItemStaysActiveWhileTheEntryPointIsUndeclared() {
        stamp(BlockerTypes.CLAIM_ARCHIVE_ENTRY_POINT);
        withVerifier(false);
        withPackageGate(false);

        Progression.of(service).transitionGoal("A", GoalStatus.COMPLETED, "fulfilled (score=0.80): score-based closure");

        assertThat(service.getGoalById("A").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(observedAsked).as("answered by the archive, not by a launch").isEmpty();
    }

    @Test
    void anArchiveEntryPointItemClosesOnceTheEntryPointIsDeclared() {
        stamp(BlockerTypes.CLAIM_ARCHIVE_ENTRY_POINT);
        withVerifier(false);
        withPackageGate(true);

        Progression.of(service).transitionGoal("A", GoalStatus.COMPLETED, "fulfilled (score=0.80): score-based closure");

        assertThat(service.getGoalById("A").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    /** With no gate to ask, the item cannot be shown fixed — an abstention is not a pass. */
    @Test
    void anArchiveEntryPointItemStaysActiveWhenNothingCanAnswer() {
        stamp(BlockerTypes.CLAIM_ARCHIVE_ENTRY_POINT);
        withVerifier(false);

        Progression.of(service).transitionGoal("A", GoalStatus.COMPLETED, "fulfilled (score=0.80): score-based closure");

        assertThat(service.getGoalById("A").getStatus()).isEqualTo(GoalStatus.ACTIVE);
    }

    @Test
    void anInjectedDefectIsStampedWithTheClaimTheGateNamed() {
        boolean injected = service.injectObservedBehaviouralDefect(
                "the packaged artifact declares no entry point, so it cannot be launched",
                List.of(), BlockerTypes.CLAIM_ARCHIVE_ENTRY_POINT);

        assertThat(injected).isTrue();
        @SuppressWarnings("unchecked")
        Map<String, GoalEntity> goals = com.walpro.autobuilder.testsupport.PlannerTree.goals(service);
        assertThat(goals.values())
                .filteredOn(g -> g.getDescription().contains("declares no entry point"))
                .singleElement()
                .satisfies(g -> assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(g).get(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.CLAIM))
                        .isEqualTo(BlockerTypes.CLAIM_ARCHIVE_ENTRY_POINT));
    }
}
