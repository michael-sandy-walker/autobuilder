package com.walpro.autobuilder.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.agent.evaluation.BuiltInEvaluator;
import com.walpro.autobuilder.agent.evolution.BuiltInEvolution;
import com.walpro.autobuilder.agent.interpretation.BuiltInInterpreter;
import com.walpro.autobuilder.agent.merge.BuiltInMerger;
import com.walpro.autobuilder.agent.planner.BuiltInPlanner;
import com.walpro.autobuilder.build.BuildExecutor;
import com.walpro.autobuilder.build.BuiltInVerifier;
import com.walpro.autobuilder.build.PackageConsolidationService;
import com.walpro.autobuilder.capability.api.Capability;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.PlanningCapability;
import com.walpro.autobuilder.client.PromptTokenBudget;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptorDigest;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityStatus;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.kernel.domain.capability.RegisteredCapability;
import com.walpro.autobuilder.kernel.domain.capability.VerificationProcedure;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.port.ModelPort;
import com.walpro.autobuilder.protocol.LLMAgentProtocolInvoker;
import com.walpro.autobuilder.protocol.planner.SystemCapabilityManifest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** The host's own capabilities in the project journal: all of them, once per build. */
class BuiltInCapabilitiesTest {
    @TempDir Path directory;
    private ProjectKernel kernel;

    @BeforeEach
    void openJournal() throws Exception {
        var files = new FileService(directory.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "baseline");
        kernel = JournalCandidateFixture.open(files).kernel();
        kernel.open("root", "Keep a ledger");
    }

    /** Every capability this build brings itself. */
    static List<Capability<?, ?>> all(ModelPort model, LLMAgentProtocolInvoker invoker) {
        return List.of(
                new BuiltInPlanner(model, invoker, mock(SystemCapabilityManifest.class)),
                new BuiltInEvolution(model, invoker, mock(PackageConsolidationService.class), new PromptTokenBudget()),
                new BuiltInEvaluator(model, invoker), new BuiltInMerger(model), new BuiltInInterpreter(model, invoker),
                new BuiltInVerifier("package", "", mock(BuildExecutor.class), null, null),
                new com.walpro.autobuilder.agent.evaluation.BuiltInCriteriaJudge(model),
                new com.walpro.autobuilder.analysis.scope.BuiltInScopeReviewer(model, invoker),
                new com.walpro.autobuilder.investigate.BuiltInInvestigator(model),
                new com.walpro.autobuilder.goal.BuiltInGoalEquivalence(model),
                new com.walpro.autobuilder.goal.BuiltInTestWriter(model),
                new com.walpro.autobuilder.goal.BuiltInTrialImplementer(model),
                new com.walpro.autobuilder.goal.BuiltInTestReviewer(model),
                new com.walpro.autobuilder.agent.evaluation.BuiltInCriteriaGrounder(model),
                new com.walpro.autobuilder.goal.BuiltInSpecificationReader(model),
                new com.walpro.autobuilder.core.stuck.BuiltInDiagnostician(model),
                new com.walpro.autobuilder.analysis.coverage.BuiltInCoverageReviewer(model),
                new com.walpro.autobuilder.goal.BuiltInInputComparison(model),
                new com.walpro.autobuilder.goal.BuiltInStillDone(model));
    }

    @Test
    void allAreRegisteredCertifiedAndActive_eachWithItsOwnExecutorAndItsVerificationNamed() throws Exception {
        var model = mock(ModelPort.class);
        var invoker = mock(LLMAgentProtocolInvoker.class);
        List<Capability<?, ?>> builtIns = all(model, invoker);

        new BuiltInCapabilities(kernel, builtIns).install();

        var state = kernel.view().state();
        assertThat(state.capabilities().values()).extracting(c -> c.descriptor().id().value().name())
                .containsExactlyInAnyOrder("planner", "evolution", "evaluation", "merge", "interpretation", "verification",
                        "criteria-judgement", "scope-review", "investigation", "goal-equivalence", "test-writing",
                        "trial-implementation", "test-review", "criteria-grounding",
                        "specification-reading", "diagnosis", "coverage-review",
                        "input-comparison", "still-done");
        assertThat(state.capabilities().values()).allSatisfy(capability -> {
            assertThat(capability.eligibleAt(Instant.now())).isTrue();
            assertThat(capability.descriptor().verification()).contains(VerificationProcedure.CONTRACT_TEST);
            assertThat(capability.descriptorDigest()).isEqualTo(CapabilityDescriptorDigest.of(capability.descriptor()));
            assertThat(state.actors()).containsKey(capability.executor());
        });
        assertThat(state.capabilities().values()).extracting(RegisteredCapability::executor).doesNotHaveDuplicates();
    }

    @Test
    void installingAgainWritesNothing_andAVersionSomeoneRevokedStaysRevoked() throws Exception {
        var builtIns = new BuiltInCapabilities(kernel, List.of(new Planner("1")));
        builtIns.install();
        long revision = kernel.committedRevision();

        builtIns.install();
        assertThat(kernel.committedRevision()).isEqualTo(revision);

        new BuiltInCapabilities(kernel, List.of(new Planner("2"))).install();
        builtIns.install();
        assertThat(status("1")).as("revoked when version 2 replaced it").isEqualTo(CapabilityStatus.REVOKED);
    }

    @Test
    void aNewBuildReplacesTheEarlierVersion() throws Exception {
        new BuiltInCapabilities(kernel, List.of(new Planner("1"))).install();
        assertThat(status("1")).isEqualTo(CapabilityStatus.ACTIVE);

        new BuiltInCapabilities(kernel, List.of(new Planner("2"))).install();

        assertThat(status("1")).isEqualTo(CapabilityStatus.REVOKED);
        assertThat(status("2")).isEqualTo(CapabilityStatus.ACTIVE);
    }

    @Test
    void theOperatorCanWithdrawABuiltInAndPutItBack() throws Exception {
        var builtIns = new BuiltInCapabilities(kernel, List.of(new Planner("1")));
        builtIns.install();
        var reference = new Planner("1").descriptor().reference();
        var capabilities = new JournalCandidateCapabilities(kernel, null, null, List.of());
        capabilities.setBuiltIns(builtIns);
        var runner = new AttemptRunner(kernel);

        assertThat(capabilities.withdraw(reference, "trial")).isEmpty();
        assertThat(runner.withheld(new Planner("1"))).hasValueSatisfying(why -> assertThat(why).contains("SUSPENDED"));

        assertThat(capabilities.rollBackTo(reference, "trial over")).isEmpty();
        assertThat(status("1")).isEqualTo(CapabilityStatus.ACTIVE);
        assertThat(runner.withheld(new Planner("1"))).isEmpty();
    }

    private CapabilityStatus status(String version) throws Exception {
        return kernel.view().state().capabilities().get(new Planner(version).descriptor().reference()).status();
    }

    private record Planner(String version) implements PlanningCapability {
        @Override
        public CapabilityDescriptor descriptor() {
            return new CapabilityDescriptor(
                    new CapabilityReference(new CapabilityId("test", "planner"), new CapabilityVersion(version)),
                    "Test planner", Set.of(CapabilityTypes.ofCycle("planner")), Set.of(), Set.of(CONTRACT), Set.of(),
                    Optional.of(VerificationProcedure.CONTRACT_TEST));
        }

        @Override
        public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
            return new CapabilityResult.Failure<>("unused", "unused", false);
        }
    }
}
