package com.walpro.autobuilder.agent.evaluation;

import com.walpro.autobuilder.agent.evolution.model.EvolutionOutcome;
import com.walpro.autobuilder.agent.evolution.model.FileMutation;
import com.walpro.autobuilder.core.build.BuildErrorClassifier.Kind;
import com.walpro.autobuilder.core.build.inject.InjectorFixRecord;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T4-CQ: an injector fix to one of the model's staged files is part of the candidate the evaluator is shown.
 */
class EvaluationAgentInjectorPreservationTest {

    @Test
    void anInjectorFixToAStagedFileIsWhatTheEvaluatorIsShown() {
        String path = "src/test/java/shop/GadgetTest.java";
        CycleContextData ctx = CycleContextData.builder()
                .projectDiff(new com.walpro.autobuilder.analysis.diff.ProjectDiffResult(null,
                        java.util.Map.of(path, "g.getKind();"), java.util.Set.of()))
                .build();
        var fix = new com.walpro.autobuilder.core.build.inject.FixProposal(
                List.of(new FileMutation(path, "g.kind();")),
                new InjectorFixRecord("declared-accessor:getKind", Kind.CANNOT_FIND_SYMBOL, "getKind", List.of(path), "rewrote"));

        CycleContextData after = EvaluationAgent.withInjectedFilesInDiff(ctx, List.of(fix));

        assertThat(after.projectDiff().changedFiles()).containsEntry(path, "g.kind();");
    }
}
