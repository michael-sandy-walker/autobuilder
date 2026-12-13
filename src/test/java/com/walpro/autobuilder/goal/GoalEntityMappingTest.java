package com.walpro.autobuilder.goal;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.walpro.autobuilder.run.goal.GoalType;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
class GoalEntityMappingTest {
    /** T4-MN: a subgoal the closure ledger does not need, or of extra origin, is an optional subgoal in the journal. */
    @Test
    void aSubgoalTheRootDoesNotNeedIsOptionalInTheJournal() {
        var required = new GoalEntity("S", "the loans endpoint", "planner", GoalType.SUBGOAL, "G");
        assertThat(GoalEntityMapping.relationshipType(required))
                .isEqualTo(com.walpro.autobuilder.kernel.domain.goal.GoalRelationshipType.REQUIRED_SUBGOAL);

        required.getMetadata().put(GoalPlannerService.NOT_REQUIRED_KEY, "given up, and its closure check passes");
        assertThat(GoalEntityMapping.relationshipType(required))
                .isEqualTo(com.walpro.autobuilder.kernel.domain.goal.GoalRelationshipType.OPTIONAL_SUBGOAL);

        var extra = new GoalEntity("E", "an unrequested test", "planner", GoalType.SUBGOAL, "G");
        extra.getMetadata().put(GoalPlannerService.SUBGOAL_ORIGIN_KEY, GoalPlannerService.SUBGOAL_ORIGIN_EXTRA);
        assertThat(GoalEntityMapping.relationshipType(extra))
                .isEqualTo(com.walpro.autobuilder.kernel.domain.goal.GoalRelationshipType.OPTIONAL_SUBGOAL);
    }


    @Test
    void everyCommittedStatusThePlannerCanHoldMapsAndTheOthersFailLoudly() {
        assertThat(GoalEntityMapping.plannerStatus(com.walpro.autobuilder.kernel.domain.goal.GoalStatus.ACTIVE))
                .isEqualTo(GoalStatus.ACTIVE);
        assertThat(GoalEntityMapping.plannerStatus(com.walpro.autobuilder.kernel.domain.goal.GoalStatus.FULFILLED))
                .isEqualTo(GoalStatus.COMPLETED);
        assertThat(GoalEntityMapping.plannerStatus(com.walpro.autobuilder.kernel.domain.goal.GoalStatus.FAILED))
                .isEqualTo(GoalStatus.GIVEN_UP);
        assertThat(GoalEntityMapping.plannerStatus(com.walpro.autobuilder.kernel.domain.goal.GoalStatus.SUBSUMED))
                .isEqualTo(GoalStatus.SUBSUMED);
        // Early fenced imports encoded a subsumed goal as CANCELLED.
        assertThat(GoalEntityMapping.plannerStatus(com.walpro.autobuilder.kernel.domain.goal.GoalStatus.CANCELLED))
                .isEqualTo(GoalStatus.SUBSUMED);
        // Suspended work would be selected as ACTIVE; nothing produces either status yet.
        assertThatThrownBy(() -> GoalEntityMapping.plannerStatus(com.walpro.autobuilder.kernel.domain.goal.GoalStatus.SUSPENDED))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("SUSPENDED");
        assertThatThrownBy(() -> GoalEntityMapping.plannerStatus(com.walpro.autobuilder.kernel.domain.goal.GoalStatus.CREATED))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("CREATED");
    }

    @Test
    void aGoalsPlanningRoundTripsThroughTheJournalsFormIntoTheMetadataItsReadersExpect() {
        // T4-MJ: the journal is the source of a goal's planning; the planner's metadata is its view, read by code that
        // expects these exact shapes (a comma-joined symbol list, the string "true", a Boolean let-go mark).
        var source = new GoalEntity("loans", "Lend books", "planner", GoalType.SUBGOAL, "root");
        var m = source.getMetadata();
        m.put("inputId", "input-2");
        m.put("sourceGoalId", "goal-from-other-project");
        m.put("earnedBy", "reverse-engineering");
        m.put("planRationale", "loans after books and members");
        m.put("undefinedSymbols", "LoanService,LoanRepository");
        m.put("criteriaBinding", new java.util.HashMap<>(java.util.Map.of("1", "SPEC", "2", "AUTHORED")));
        m.put(com.walpro.autobuilder.run.build.BlockerTypes.ORIGINATING_GATE_KEY, "boot-gate");
        m.put(com.walpro.autobuilder.run.build.BlockerTypes.BOOT_CLAIM_KEY, "criterion");
        m.put(com.walpro.autobuilder.run.build.BlockerTypes.BOOT_CLAIM_CRITERIA_KEY, java.util.List.of("GET /loans returns 200"));
        m.put(com.walpro.autobuilder.run.build.BlockerTypes.METADATA_KEY, "BUILD_FIX");
        m.put(com.walpro.autobuilder.goal.IntentCheck.WORK_ITEM_KEY, "true");
        m.put(SubsumptionReason.METADATA_KEY, "COVERED");
        m.put(GoalPlannerService.LET_GO_KEY, Boolean.TRUE);

        var planning = GoalEntityMapping.planning(source);
        var target = new GoalEntity("loans", "Lend books", "planner", GoalType.SUBGOAL, "root");

        assertThat(GoalEntityMapping.applyPlanning(target, planning)).isTrue();
        assertThat(GoalEntityMapping.planning(target)).isEqualTo(planning);
        assertThat(target.getMetadata()).isEqualTo(source.getMetadata());
        assertThat(GoalEntityMapping.applyPlanning(target, planning)).as("already as committed").isFalse();
        assertThat(GoalEntityMapping.applyPlanning(target,
                com.walpro.autobuilder.kernel.domain.goal.GoalPlanning.NONE)).isTrue();
        assertThat(target.getMetadata()).isEmpty();
    }

    @Test
    void aCommittedStatusIsPutOnThePlannersGoalAndAReopenedGoalLosesItsBank() {
        var goal = new GoalEntity("debits", "Record debits", "planner", GoalType.SUBGOAL, "root");
        var decided = java.time.Instant.parse("2026-12-07T10:00:00Z");
        var fulfilled = new GoalLifecycleCommands.CommittedGoal("debits", "root", false, "Record debits",
                java.util.List.of("Records a debit"), false, GoalStatus.COMPLETED, decided, "debit observed",
                com.walpro.autobuilder.kernel.domain.goal.GoalPlanning.NONE);

        assertThat(GoalEntityMapping.applyCommittedStatus(goal, fulfilled)).isTrue();
        assertThat(goal.getStatus()).isEqualTo(GoalStatus.COMPLETED);
        assertThat(goal.getCompleted()).isEqualTo(decided);
        assertThat(goal.getResolution()).isEqualTo("debit observed");
        assertThat(GoalEntityMapping.applyCommittedStatus(goal, fulfilled)).as("already as committed").isFalse();

        goal.getMetadata().put("criteriaPassStatus", java.util.Map.of("1", true));
        var reopened = new GoalLifecycleCommands.CommittedGoal("debits", "root", false, "Record debits",
                java.util.List.of("Records a debit"), false, GoalStatus.ACTIVE, decided.plusSeconds(60), "reopened",
                com.walpro.autobuilder.kernel.domain.goal.GoalPlanning.NONE);

        assertThat(GoalEntityMapping.applyCommittedStatus(goal, reopened)).isTrue();
        assertThat(goal.getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(goal.getCompleted()).isNull();
        assertThat(goal.getResolution()).isNull();
        assertThat(goal.getMetadata()).doesNotContainKey("criteriaPassStatus");
    }

}
