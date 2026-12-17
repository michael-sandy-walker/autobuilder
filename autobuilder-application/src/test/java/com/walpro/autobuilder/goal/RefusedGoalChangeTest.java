package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.testsupport.Commands;

import com.walpro.autobuilder.graph.goal.GoalGraphService;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.run.ProjectJournal;
import com.walpro.autobuilder.run.build.BlockerTypes;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.testsupport.PlannerJournals;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * T4-MD step 2: a goal change the kernel refuses is never visible in the tree -- not after the call, and not while
 * the journal is deciding. The journal here looks at the planner's tree at the moment it is asked, then refuses.
 */
class RefusedGoalChangeTest {

    private RefusingJournal journal;
    private GoalPlannerService planner;

    @BeforeEach
    void setUp() throws IOException {
        planner = PlannerJournals.planner(mock(FileService.class), mock(GoalGraphService.class),
                mock(GoalPlannerConfigProperties.class), inner -> journal = new RefusingJournal(inner));
        Commands.of(planner).resetInitialGoal("root", "Keep a balanced ledger");
        Commands.of(planner).addSubGoal("entries", "Record ledger entries", true);
        Commands.of(planner).setAcceptanceCriteria("entries", List.of("an entry is stored"));
        Commands.of(planner).publishGoalDefinitions();
    }

    @Test
    void aRefusedCriteriaChangeIsNeverVisible() {
        Supplier<Object> criteria = () -> com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(planner.getGoalById("entries")).get("acceptanceCriteria");
        journal.refuseNextWrite(criteria);

        assertThatThrownBy(() -> Commands.of(planner).setAcceptanceCriteria("entries", List.of("an entry is stored twice")))
                .isInstanceOf(IllegalStateException.class);

        assertThat(journal.seen).isEqualTo(List.of("an entry is stored"));
        assertThat(criteria.get()).isEqualTo(List.of("an entry is stored"));
    }

    @Test
    void aRefusedRewordingIsNeverVisible() {
        Supplier<Object> wording = () -> planner.getGoalById("entries").getDescription();
        journal.refuseNextWrite(wording);

        assertThatThrownBy(() -> Commands.of(planner).updateDescription("entries", "Record and delete ledger entries"))
                .isInstanceOf(IllegalStateException.class);

        assertThat(journal.seen).isEqualTo("Record ledger entries");
        assertThat(wording.get()).isEqualTo("Record ledger entries");
    }

    @Test
    void aRefusedDefinitionStampIsNeverVisible() {
        Supplier<Object> gate = () -> BlockerTypes.originatingGate(planner.getGoalById("entries"));
        journal.refuseNextWrite(gate);

        assertThatThrownBy(() -> Commands.of(planner).updateWorkItem("entries", item -> item.withOriginatingGate("boot-gate")))
                .isInstanceOf(IllegalStateException.class);

        assertThat(journal.seen).isNull();
        assertThat(gate.get()).isNull();
    }

    @Test
    void aDefinitionKeyCannotBeWrittenAsWorkingState() {
        assertThatThrownBy(() -> Commands.of(planner).setGoalMetadataString("entries", "originatingGate", "boot-gate"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(BlockerTypes.originatingGate(planner.getGoalById("entries"))).isNull();
    }

    @Test
    void aRefusedNewGoalNeverJoinsTheTree() {
        Supplier<Object> created = () -> planner.getGoalById("totals");
        journal.refuseNextWrite(created);

        assertThatThrownBy(() -> Commands.of(planner).addSubGoal("totals", "Report the totals", false))
                .isInstanceOf(IllegalStateException.class);

        assertThat(journal.seen).isNull();
        assertThat(created.get()).isNull();
        assertThat(planner.getAllGoals()).extracting(com.walpro.autobuilder.run.goal.GoalView::getId)
                .containsExactlyInAnyOrder("root", "entries");
    }

    /** Delegates to the test journal; armed, it records what the tree shows when a write arrives and refuses it. */
    private static final class RefusingJournal implements ProjectJournal {
        private final ProjectJournal inner;
        private Supplier<Object> probe;
        Object seen;

        RefusingJournal(ProjectJournal inner) {
            this.inner = inner;
        }

        void refuseNextWrite(Supplier<Object> probe) {
            this.probe = probe;
        }

        @Override
        public <T> Optional<T> locked(Work<T> work) throws IOException {
            if (probe == null) return inner.locked(work);
            seen = probe.get();
            probe = null;
            throw new IOException("refused by the test journal");
        }

        @Override
        public Optional<Committed> committed() throws IOException {
            return inner.committed();
        }

        @Override
        public Map<GoalId, com.walpro.autobuilder.kernel.domain.goal.GoalStatus> goalStatusesAt(long revision)
                throws IOException {
            return inner.goalStatusesAt(revision);
        }

        @Override
        public PublishedTree publishedTree(Committed committed) throws IOException {
            return inner.publishedTree(committed);
        }

        @Override
        public ContentReference storeText(String text) throws IOException {
            return inner.storeText(text);
        }
    }
}
