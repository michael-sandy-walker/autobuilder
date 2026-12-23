package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.testsupport.Commands;

import com.walpro.autobuilder.testsupport.Progression;

import com.walpro.autobuilder.testsupport.PlannerJournals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.graph.goal.GoalGraphService;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;
/**
 * T2-EH / T4-BP (promoting direction): the convergence-stall verify-before-pause re-verifies
 * active leaf subgoals against the current code and promotes those that pass, then attempts root
 * completion — so a near-complete artifact is verified rather than abandoned by the T4-I brake.
 */
@ExtendWith(MockitoExtension.class)
class GoalPlannerServiceVerifyBeforePauseTest {

    @Mock private FileService fileService;
    @Mock private GoalGraphService goalGraphService;
    @Mock private GoalPlannerConfigProperties goalPlannerConfig;
    @Mock private CriteriaVerificationService criteriaVerificationService;

    private GoalFixture service;

    @BeforeEach
    void setUp() {
        service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        service.setCriteriaVerificationService(criteriaVerificationService);
        PlannerJournals.confirmsOnTheSecondLook(criteriaVerificationService);
    }

    private GoalEntity subgoalWithCriteria(String id, String parentId, String criterion) {
        GoalEntity sg = new GoalEntity(id, "leaf-" + id, "planner", GoalType.SUBGOAL, parentId);
        sg.setStatus(GoalStatus.ACTIVE);
        Map<String, Object> md = new LinkedHashMap<>();
        md.put("acceptanceCriteria", List.of(criterion));
        md.put(GoalWorkingState.MERGES, 1);
        sg.setMetadata(md);
        return sg;
    }

    private void installTree(GoalEntity root, GoalEntity... subgoals) {
        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        for (GoalEntity sg : subgoals) goalMap.put(sg.getId(), sg);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, root.getId());
        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-1")
                .previousOutput(Map.of("Foo.java", "class Foo {}"))
                .build();
        service.setCurrentCycleContext(ctx);
    }

    private CycleContextData ctx() {
        return CycleContextData.builder()
                .cycleName("cycle-1")
                .previousOutput(Map.of("Foo.java", "class Foo {}"))
                .build();
    }

    @Test
    void allCriteriaVerified_promotesLeaf_andCompletesRoot() throws IOException {
        lenient().doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).markCompleted(anyString());

        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity leaf = subgoalWithCriteria("A", "G", "Books endpoint returns 200");
        installTree(root, leaf);

        // Verification confirms the single criterion against the current code.
        when(criteriaVerificationService.verifyAndRecord(any(), eq("A"), any(), any()))
                .thenReturn(Map.of(1, true));
        // T4-BP-3 completion gate corroborates (no unconfirmed criteria).
        when(criteriaVerificationService.verifyCompletion(org.mockito.ArgumentMatchers.any(), any(), any(), any()))
                .thenReturn(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification.allClear());

        var result = Progression.of(service).verifyAndPromoteBeforePause(ctx());

        assertThat(service.getGoalById("A").getStatus()).isEqualTo(GoalStatus.COMPLETED);
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.COMPLETED);
        assertThat(result.promoted()).isEqualTo(1);
        assertThat(result.rootCompleted()).isTrue();
        assertThat(result.madeProgress()).isTrue();
    }

    @Test
    void criteriaNotVerified_noPromotion_rootStaysActive() {
        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity leaf = subgoalWithCriteria("A", "G", "ISBN 13-digit validation present");
        installTree(root, leaf);

        // The criterion is not satisfied by the current code.
        when(criteriaVerificationService.verifyAndRecord(any(), eq("A"), any(), any()))
                .thenReturn(Map.of(1, false));

        var result = Progression.of(service).verifyAndPromoteBeforePause(ctx());

        assertThat(service.getGoalById("A").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(result.promoted()).isZero();
        assertThat(result.rootCompleted()).isFalse();
        assertThat(result.madeProgress()).isFalse();
    }

    @Test
    void emptyVerification_abstains_noPromotion() {
        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity leaf = subgoalWithCriteria("A", "G", "anything");
        installTree(root, leaf);

        // LLM failure / unparseable → empty map → never treated as a pass.
        when(criteriaVerificationService.verifyAndRecord(any(), eq("A"), any(), any()))
                .thenReturn(Map.of());

        var result = Progression.of(service).verifyAndPromoteBeforePause(ctx());

        assertThat(service.getGoalById("A").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(result.madeProgress()).isFalse();
    }

    @Test
    void anAnswerForOnlySomeCriteria_promotesNothing() {
        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity leaf = subgoalWithCriteria("A", "G", "Books endpoint returns 200");
        leaf.setAcceptanceCriteria(List.of("Books endpoint returns 200", "ISBN is validated"));
        installTree(root, leaf);

        // T4-MD step 3: the same rule as before a prune -- the second criterion was never answered.
        when(criteriaVerificationService.verifyAndRecord(any(), eq("A"), any(), any()))
                .thenReturn(Map.of(1, true));

        var result = Progression.of(service).verifyAndPromoteBeforePause(ctx());

        assertThat(service.getGoalById("A").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(result.madeProgress()).isFalse();
    }

    @Test
    void criteriaAlreadyBanked_promotedWithoutVerificationCall() throws IOException {
        lenient().doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).markCompleted(anyString());

        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity leaf = subgoalWithCriteria("A", "G", "Members endpoint exists");
        // Already banked: the brake's "merges land, never promoted" case.
        leaf.getMetadata().put("criteriaPassStatus", Map.of("1", true));
        installTree(root, leaf);

        when(criteriaVerificationService.verifyCompletion(org.mockito.ArgumentMatchers.any(), any(), any(), any()))
                .thenReturn(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification.allClear());

        var result = Progression.of(service).verifyAndPromoteBeforePause(ctx());

        assertThat(service.getGoalById("A").getStatus()).isEqualTo(GoalStatus.COMPLETED);
        assertThat(result.promoted()).isEqualTo(1);
        // No LLM verification needed for an already-banked criterion.
        verify(criteriaVerificationService, never()).verifyAndRecord(any(), eq("A"), any(), any());
    }

    @Test
    void completedRoot_returnsCompletedWithoutWork() {
        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.COMPLETED);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, new LinkedHashMap<>(Map.of("G", root)));
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        var result = Progression.of(service).verifyAndPromoteBeforePause(ctx());

        assertThat(result.rootCompleted()).isTrue();
        verifyNoInteractions(criteriaVerificationService);
    }

    /**
     * T4-DY: the planner asked to prune a subgoal whose work is done (run 2026-09-29_12-49-16: merged
     * twice, run at 16/16, pruned as "superseded by replanning"). Verified against the current code, it is
     * fulfilled instead, and the planner is told not to prune it.
     */
    @Test
    void aSubgoalWhoseCriteriaHoldIsFulfilledInsteadOfPruned() {
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = subgoalWithCriteria("A", "G", "Every test in QuillSpecTest passes");
        GoalEntity notDone = subgoalWithCriteria("B", "G", "An empty well is refused");
        installTree(root, done, notDone);
        when(criteriaVerificationService.verifyAndRecord(any(), eq("A"), any(), any())).thenReturn(Map.of(1, true));
        when(criteriaVerificationService.verifyAndRecord(any(), eq("B"), any(), any())).thenReturn(Map.of(1, false));

        assertThat(Progression.of(service).fulfilledInsteadOfPruned("A", ctx())).isTrue();
        assertThat(service.getGoalById("A").getStatus()).isEqualTo(GoalStatus.COMPLETED);

        assertThat(Progression.of(service).fulfilledInsteadOfPruned("B", ctx())).as("not done: the planner may prune it").isFalse();
        assertThat(service.getGoalById("B").getStatus()).isEqualTo(GoalStatus.ACTIVE);
    }

    @Test
    void noObservationMeansThePlannerMayPrune() {
        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity leaf = subgoalWithCriteria("A", "G", "Every test in QuillSpecTest passes");
        installTree(root, leaf);
        when(criteriaVerificationService.verifyAndRecord(any(), eq("A"), any(), any())).thenReturn(Map.of());

        assertThat(Progression.of(service).fulfilledInsteadOfPruned("A", ctx())).isFalse();
        assertThat(Progression.of(service).fulfilledInsteadOfPruned("absent", ctx())).isFalse();
        assertThat(service.getGoalById("A").getStatus()).isEqualTo(GoalStatus.ACTIVE);
    }
}
