package com.walpro.autobuilder.roles.evaluation;

import com.walpro.autobuilder.run.evolution.EvolutionOutcome;
import com.walpro.autobuilder.run.evolution.FileMutation;
import com.walpro.autobuilder.run.build.BuildErrorKind;
import com.walpro.autobuilder.run.build.InjectorFixRecord;
import com.walpro.autobuilder.run.CycleContextData;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T4-CQ: an injector fix to one of the model's staged files is part of the candidate the evaluator is shown.
 */
class EvaluationCoordinatorInjectorPreservationTest {

    @Test
    void anInjectorFixToAStagedFileIsWhatTheEvaluatorIsShown() {
        String path = "src/test/java/shop/GadgetTest.java";
        CycleContextData ctx = CycleContextData.builder()
                .projectDiff(new com.walpro.autobuilder.run.analysis.ProjectDiffResult(null,
                        java.util.Map.of(path, "g.getKind();"), java.util.Set.of()))
                .build();
        var fix = new com.walpro.autobuilder.build.inject.FixProposal(
                List.of(new FileMutation(path, "g.kind();")),
                new InjectorFixRecord("declared-accessor:getKind", BuildErrorKind.CANNOT_FIND_SYMBOL, "getKind", List.of(path), "rewrote"));

        CycleContextData after = EvaluationCoordinator.withInjectedFilesInDiff(ctx, List.of(fix));

        assertThat(after.projectDiff().changedFiles()).containsEntry(path, "g.kind();");
    }
}
