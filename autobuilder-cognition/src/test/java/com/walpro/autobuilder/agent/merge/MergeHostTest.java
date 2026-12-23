package com.walpro.autobuilder.agent.merge;

import com.walpro.autobuilder.port.CapabilityRunner;
import com.walpro.autobuilder.run.merge.FileVariant;
import com.walpro.autobuilder.run.merge.MergeOutcome;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.MergeCapability;
import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.port.ChatResponse;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.model.SubgoalMetadata;
import com.walpro.autobuilder.protocol.merge.MergeProtocolContract;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** T4-ME merge role: the host briefs a merger it can swap, and reads its typed answer back as the merge outcome. */
class MergeHostTest {

    private static final List<FileVariant> VARIANTS = List.of(
            new FileVariant("class A { void a() {} }", Set.of(new SubgoalMetadata("g-1", "Add a")), "cycle-1", 0.8),
            new FileVariant("class A { void b() {} }", Set.of(new SubgoalMetadata("g-2", "Add b")), "cycle-2", null));

    private static CycleContextData cycle() {
        return CycleContextData.builder().cycleName("cycle-3").currentGoalId("root")
                .currentGoalDescription("Build A").currentSubGoalDescription("Add a and b").build();
    }

    /** A merger a test writes: it answers with what it is given and keeps the requests it was asked. */
    private static final class ScriptedMerger implements MergeCapability {
        final List<Request> asked = new ArrayList<>();
        final Answer answer;
        final Set<CapabilityContract> contracts;

        ScriptedMerger(Answer answer, Set<CapabilityContract> contracts) {
            this.answer = answer;
            this.contracts = contracts;
        }

        @Override
        public CapabilityDescriptor descriptor() {
            return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("test", "merger"),
                    new CapabilityVersion("1")), "scripted merger", Set.of(), Set.of(), contracts, Set.of());
        }

        @Override
        public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
            asked.add(request);
            return new CapabilityResult.Success<>(answer, List.of(), Map.of());
        }
    }

    @Test
    void aSwappedMergerIsAskedWithEveryVersionAndTheCyclesPrompt() {
        var merger = new ScriptedMerger(new MergeCapability.Merged("class A { void a() {} void b() {} }", "both", "raw"),
                Set.of(MergeCapability.CONTRACT));

        MergeOutcome outcome = new MergeHost(merger, CapabilityRunner.unrecorded()).merge("A.java", "class A {}", VARIANTS, cycle());

        var request = merger.asked.get(0);
        assertThat(request.path()).isEqualTo("A.java");
        assertThat(request.base()).isEqualTo("class A {}");
        assertThat(request.goal()).isEqualTo("Add a and b");
        assertThat(request.cycle()).isEqualTo("cycle-3");
        assertThat(request.versions()).containsExactly(
                new MergeCapability.Version("class A { void a() {} }", "cycle-1", List.of("Add a"), 0.8),
                new MergeCapability.Version("class A { void b() {} }", "cycle-2", List.of("Add b"), null));
        assertThat(MergeHost.prompt(request.evidence()))
                .isEqualTo(MergeProtocolContract.getUserPrompt("A.java", "class A {}", VARIANTS, cycle()));
        assertThat(outcome).isEqualTo(new MergeOutcome(true, "class A { void a() {} void b() {} }", "both"));
    }

    @Test
    void anUnusableAnswerKeepsTheBaseAndSaysWhy() {
        var merger = new ScriptedMerger(new MergeCapability.Unusable("Invalid merge response format", "x"),
                Set.of(MergeCapability.CONTRACT));

        assertThat(new MergeHost(merger, CapabilityRunner.unrecorded()).merge("A.java", "class A {}", VARIANTS, cycle()))
                .isEqualTo(new MergeOutcome(false, "class A {}", "Invalid merge response format"));
    }

    @Test
    void aMergerThatDoesNotAnswerTheMergeContractIsRefused() {
        var other = new ScriptedMerger(null, Set.of(com.walpro.autobuilder.capability.api.PlanningCapability.CONTRACT));

        assertThatThrownBy(() -> new MergeHost(other, CapabilityRunner.unrecorded())).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not answer the merge contract");
    }

    @Test
    void aMergerCannotChangeWhatItWasAsked() {
        var versions = new ArrayList<>(List.of(new MergeCapability.Version("x", "c", List.of(), null)));
        var request = new MergeCapability.Request("A.java", "", versions, "g", List.of(), "c");
        versions.clear();
        assertThat(request.versions()).hasSize(1);
        assertThatThrownBy(() -> request.versions().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    private static MergeOutcome builtIn(String reply) {
        LLMClient client = mock(LLMClient.class);
        ChatResponse body = reply == null ? null : mock(ChatResponse.class);
        if (body != null) when(body.getFirstContent()).thenReturn(reply);
        when(client.ask(any())).thenReturn(ResponseEntity.ok(body));
        return new MergeHost(new BuiltInMerger(client), CapabilityRunner.unrecorded()).merge("A.java", "class A {}", VARIANTS, cycle());
    }

    @Test
    void theBuiltInsAnswersAreTheOldAdaptersOutcomes() {
        assertThat(builtIn("```java [A.java]\nclass A { void a() {} void b() {} }\n```"))
                .isEqualTo(new MergeOutcome(true, "class A { void a() {} void b() {} }", null));
        assertThat(builtIn("no block here"))
                .isEqualTo(new MergeOutcome(false, "class A {}", "Invalid merge response format"));
        assertThat(builtIn(null))
                .isEqualTo(new MergeOutcome(false, "class A {}", "Empty or null LLM response"));
    }
}
