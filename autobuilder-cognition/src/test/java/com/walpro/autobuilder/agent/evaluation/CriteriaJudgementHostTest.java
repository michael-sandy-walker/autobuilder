package com.walpro.autobuilder.agent.evaluation;

import com.walpro.autobuilder.capability.api.Capability;
import com.walpro.autobuilder.capability.api.CriteriaJudgementCapability;
import com.walpro.autobuilder.capability.api.CriteriaJudgementCapability.Judged;
import com.walpro.autobuilder.capability.api.CriteriaJudgementCapability.Met;
import com.walpro.autobuilder.capability.api.CriteriaJudgementCapability.NotJudged;
import com.walpro.autobuilder.capability.api.CriteriaJudgementCapability.NotMet;
import com.walpro.autobuilder.capability.api.CriteriaJudgementCapability.OutsideTheFiles;
import com.walpro.autobuilder.capability.api.CriteriaJudgementCapability.Unusable;
import com.walpro.autobuilder.capability.api.CriteriaJudgementCapability.Verdict;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.graph.agent.AgentGraphService;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.port.CapabilityRunner;
import com.walpro.autobuilder.port.ModelPort;
import com.walpro.autobuilder.run.CycleContextData;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** T4-ME: another criteria judge's verdicts alone decide what a closure, a promotion and a look are told. */
class CriteriaJudgementHostTest {

    private static final CapabilityRunner.Scope CLOSING = new CapabilityRunner.Scope("cycle-7", List.of("root"));
    private static final List<String> TWO = List.of("ink is stored", "ink is poured");
    private static final Map<String, String> FILES = Map.of("Ink.java", "class Ink {}");

    private final List<CapabilityRunner.Scope> attempts = new ArrayList<>();
    private final List<CriteriaJudgementCapability.Request> asked = new ArrayList<>();
    private final AgentGraphService graph = mock(AgentGraphService.class);
    private CriteriaJudgementCapability.Answer answer;
    private Optional<String> withheld = Optional.empty();

    private final CriteriaVerificationService host = new CriteriaVerificationService(new CriteriaJudgementCapability() {
        @Override
        public CapabilityDescriptor descriptor() {
            return new BuiltInCriteriaJudge(mock(ModelPort.class)).descriptor();
        }

        @Override
        public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
            asked.add(request);
            return new CapabilityResult.Success<>(answer, List.of(), Map.of());
        }
    }, new CapabilityRunner() {
        @Override
        public <I, O> CapabilityResult<O> run(Capability<I, O> capability, I request, Scope scope, Predicate<O> usable) {
            attempts.add(scope);
            return CapabilityRunner.unrecorded().run(capability, request, scope, usable);
        }

        @Override
        public Optional<String> withheld(Capability<?, ?> capability) {
            return withheld;
        }
    }, graph);

    @Test
    void aClosureIsToldWhatTheVerdictsSay() {
        assertThat(closing(new Met(""), new Met(""))).satisfies(v -> {
            assertThat(v.answered()).isTrue();
            assertThat(v.unconfirmed()).isEmpty();
        });
        assertThat(closing(new Met(""), new NotMet("no pour method")).unconfirmedCriteria()).containsExactly("ink is poured");
        assertThat(closing(new Met(""), new OutsideTheFiles(List.of("tally.py"))).outsideTree()).singleElement().asString()
                .contains("ink is poured", "tally.py");
        assertThat(attempts).hasSize(3).containsOnly(CLOSING);
    }

    /** Nobody judged it: no work is raised on it and nothing closes over it. */
    @Test
    void aCriterionNotJudgedPutsTheClosureOff_andIsNeverCountedAsNotMet() {
        assertThat(closing(new Met(""), new NotJudged("left out")).answered()).isFalse();
        assertThat(closing(new NotMet(""), new NotJudged("left out")).unconfirmedCriteria()).containsExactly("ink is stored");
        verify(graph, never()).recordCompletionResults(anyList());

        answer = new Unusable("bad format", "raw");
        assertThat(host.verifyCompletion(CLOSING, "ink", TWO, FILES).answered()).isFalse();
    }

    @Test
    void aSubgoalIsAnsweredOnlyWhenEveryCriterionIsJudgedOrOneIsNotMet() {
        answer = new Judged(List.of(new Met(""), new NotJudged("left out")));
        assertThat(host.verifyAndRecord(cycle(), "sg")).as("not 'all met'").isEmpty();
        answer = new Judged(List.of(new NotMet(""), new NotJudged("left out")));
        assertThat(host.verifyAndRecord(cycle(), "sg")).isEqualTo(Map.of(1, false));
        assertThat(attempts).as("a look").isEmpty();

        answer = new Judged(List.of(new Met(""), new Met("")));
        assertThat(host.verifyForPromotion(cycle(), "sg")).isEqualTo(Map.of(1, true, 2, true));
        assertThat(attempts).singleElement().satisfies(scope -> assertThat(scope.goals()).contains("sg"));
    }

    @Test
    void aJudgeTheJournalWithholdsIsNotAsked_notEvenForALook() {
        withheld = Optional.of("criteria-judgement is SUSPENDED in the project journal");

        assertThat(host.verifyAndRecord(cycle(), "sg")).isEmpty();
        assertThat(host.verifyCompletion(CLOSING, "ink", TWO, FILES).answered()).isFalse();
        assertThat(asked).isEmpty();
        assertThat(host.withheld()).isEqualTo(withheld);
    }

    private CriteriaVerificationService.CompletionVerification closing(Verdict... verdicts) {
        answer = new Judged(List.of(verdicts));
        return host.verifyCompletion(CLOSING, "ink", TWO, FILES);
    }

    private static CycleContextData cycle() {
        return CycleContextData.builder().cycleName("cycle-7").currentSubGoalId("sg").currentSubGoalDescription("ink")
                .currentSubGoalCriteria(TWO).previousOutput(FILES).build();
    }
}
