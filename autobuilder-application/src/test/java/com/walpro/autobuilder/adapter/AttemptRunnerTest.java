package com.walpro.autobuilder.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.capability.api.Capability;
import com.walpro.autobuilder.capability.api.EvaluationCapability;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.InterpretationCapability;
import com.walpro.autobuilder.capability.api.MergeCapability;
import com.walpro.autobuilder.capability.api.PlanningCapability;
import com.walpro.autobuilder.capability.api.VerificationCapability;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.kernel.domain.capability.VerificationProcedure;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttempt;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionStatus;
import com.walpro.autobuilder.kernel.event.execution.ExecutionCompleted;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.port.CapabilityRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** T4-MC step 6: every capability call is an attempt in the project journal, with its start, its end and its result. */
class AttemptRunnerTest {
    private static final CapabilityRunner.Scope CYCLE = new CapabilityRunner.Scope("cycle-1", List.of("root"));

    @TempDir Path directory;
    private FileService files;
    private ProjectKernel kernel;
    private AttemptRunner runner;

    @BeforeEach
    void openJournal() throws Exception {
        files = new FileService(directory.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "baseline");
        kernel = JournalCandidateFixture.open(files).kernel();
        kernel.open("root", "Keep a ledger");
        runner = new AttemptRunner(kernel);
    }

    @Test
    void eachKindOfCallLeavesAStartedAndFinishedAttemptWithItsResult() throws Exception {
        ask("planner", PlanningCapability.CONTRACT, new PlanningCapability.NothingToPlan("complete", null));
        ask("evaluation", EvaluationCapability.CONTRACT, new EvaluationCapability.Assessment(1.0,
                EvaluationCapability.Acceptance.ACCEPTED, EvaluationCapability.Progress.FULFILLED, "", "", List.of(), null));
        ask("merge", MergeCapability.CONTRACT, new MergeCapability.Merged("both", "", null));
        ask("verification", VerificationCapability.CONTRACT, new VerificationCapability.Failed("does not build", List.of(), false));
        ask("interpretation", InterpretationCapability.CONTRACT, new InterpretationCapability.Advice("ok", "", "", List.of(), null));

        assertThat(attempts()).hasSize(5).allSatisfy(attempt -> {
            assertThat(attempt.status()).isEqualTo(ExecutionStatus.SUCCEEDED);
            assertThat(attempt.startedAt()).isPresent();
            assertThat(attempt.completedAt()).isPresent();
        });
        assertThat(attempts()).extracting(attempt -> attempt.capability().id().value().name())
                .containsExactlyInAnyOrder("planner", "evaluation", "merge", "verification", "interpretation");
        assertThat(results()).containsExactly("NothingToPlan", "Assessment", "Merged", "Failed", "Advice");
    }

    @Test
    void anAnswerNobodyCanUseIsAFailedAttempt_andIsStillReturned() throws Exception {
        var unusable = new PlanningCapability.Unusable("bad format", "raw");

        assertThat(ask("planner", PlanningCapability.CONTRACT, unusable)).isEqualTo(success(unusable));

        assertThat(attempts()).singleElement().extracting(ExecutionAttempt::status).isEqualTo(ExecutionStatus.FAILED);
        assertThat(results()).containsExactly("Unusable");
    }

    @Test
    void aCallThatThrowsIsAFailedAttempt() throws Exception {
        var broken = installed(new Scripted("planner", PlanningCapability.CONTRACT, request -> {
            throw new IllegalStateException("the model is gone");
        }));

        assertThatThrownBy(() -> runner.run(broken, "plan", CYCLE, answer -> true)).hasMessage("the model is gone");

        assertThat(attempts()).singleElement().extracting(ExecutionAttempt::status).isEqualTo(ExecutionStatus.FAILED);
    }

    @Test
    void aCapabilityTheJournalDoesNotAllowIsNotAsked() throws Exception {
        List<String> asked = new ArrayList<>();
        var first = installed(new Scripted("planner", PlanningCapability.CONTRACT, request -> {
            asked.add(request);
            return "a plan";
        }));
        // A later build's version takes its place, which revokes this one.
        new BuiltInCapabilities(kernel, List.of(new Scripted("planner", "2", PlanningCapability.CONTRACT, request -> ""))).install();

        var answer = runner.run(first, "plan", CYCLE, any -> true);

        assertThat(answer).isInstanceOfSatisfying(CapabilityResult.Failure.class,
                failure -> assertThat(failure.explanation()).contains("REVOKED"));
        assertThat(asked).isEmpty();
        assertThat(attempts()).isEmpty();
    }

    @Test
    void aCallForAClosedSubgoalIsRecordedForTheGoalAboveIt() throws Exception {
        var planner = installed(new Scripted("planner", PlanningCapability.CONTRACT, request -> "a plan"));

        runner.run(planner, "plan", new CapabilityRunner.Scope("cycle-1", List.of("closed", "root")), answer -> true);

        var root = kernel.view().state().goals().keySet().iterator().next();
        assertThat(attempts()).singleElement().extracting(ExecutionAttempt::goalId).isEqualTo(root);
    }

    @Test
    void whereNothingCanBeRecordedTheCapabilityIsAskedAllTheSame() throws Exception {
        var planner = new Scripted("planner", PlanningCapability.CONTRACT, request -> "a plan");

        assertThat(runner.run(planner, "plan", CYCLE, answer -> true)).as("not installed").isEqualTo(success("a plan"));
        installed(planner);
        assertThat(runner.run(planner, "plan", new CapabilityRunner.Scope("cycle-1", List.of()), answer -> true))
                .as("no goal").isEqualTo(success("a plan"));

        assertThat(attempts()).isEmpty();
    }

    private CapabilityResult<Object> ask(String name, CapabilityContract contract, Object answer) throws Exception {
        return runner.run(installed(new Scripted(name, contract, request -> answer)), "request", CYCLE,
                given -> !given.getClass().getSimpleName().equals("Unusable"));
    }

    private Scripted installed(Scripted capability) throws Exception {
        new BuiltInCapabilities(kernel, List.of(capability)).install();
        return capability;
    }

    private List<ExecutionAttempt> attempts() throws Exception {
        return List.copyOf(kernel.view().state().attempts().values());
    }

    /** What each finished attempt came to, in the order they finished. */
    private List<String> results() throws Exception {
        return kernel.journal().readAfter(0, Integer.MAX_VALUE).stream().map(event -> event.payload())
                .filter(ExecutionCompleted.class::isInstance).map(event -> ((ExecutionCompleted) event).explanation()).toList();
    }

    private static CapabilityResult<Object> success(Object answer) {
        return new CapabilityResult.Success<>(answer, List.of(), Map.of());
    }

    private record Scripted(String name, String version, CapabilityContract contract, Function<String, Object> answer)
            implements Capability<String, Object> {
        Scripted(String name, CapabilityContract contract, Function<String, Object> answer) {
            this(name, "1", contract, answer);
        }

        @Override
        public CapabilityDescriptor descriptor() {
            return new CapabilityDescriptor(
                    new CapabilityReference(new CapabilityId("test", name), new CapabilityVersion(version)), "Scripted " + name,
                    Set.of(CapabilityTypes.ofCycle(name)), Set.of(), Set.of(contract), Set.of(),
                    Optional.of(VerificationProcedure.CONTRACT_TEST));
        }

        @Override
        public CapabilityResult<Object> execute(String request, ExecutionContext context) {
            return success(answer.apply(request));
        }
    }
}
