package com.walpro.autobuilder.adapter;

import com.walpro.autobuilder.capability.api.CandidateCapability;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.ResourceBudget;
import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.capability.CapabilityCommands.Certify;
import com.walpro.autobuilder.kernel.decision.SubmissionResult;
import com.walpro.autobuilder.kernel.domain.authority.ActorType;
import com.walpro.autobuilder.kernel.domain.authority.AuthorityContext;
import com.walpro.autobuilder.kernel.domain.capability.CandidateWrite;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptorDigest;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityStatus;
import com.walpro.autobuilder.kernel.domain.evidence.Evidence;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceSubject;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceType;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;
import com.walpro.autobuilder.kernel.domain.execution.InvocationId;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.handler.capability.CapabilityCommandHandlers;
import com.walpro.autobuilder.persistence.KernelPersistenceJson;
import com.walpro.autobuilder.platform.StateBucket;
import com.walpro.autobuilder.platform.StateHolder;
import com.walpro.autobuilder.port.BuildTool;
import com.walpro.autobuilder.run.build.BuildResult;
import com.walpro.autobuilder.settings.CapabilityExecutionProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

/**
 * T4-MO: certifies a proposed candidate provider by itself (the user, 2026-12-14: certification is automatic,
 * promotion always the user's). The certifier is an actor of its own, never the proposer. It checks the provider
 * against its registration and contract, then replays the project's recorded tasks on it, each in a scratch copy of
 * the files the task saw: every answer must stay inside the provider's write scope and change something; an answer
 * that compiles, built the way the loop builds, goes to the loop's evaluator with the evidence the loop gives it (the
 * user, 2026-12-14: the bar is the loop's own verdict). The evaluator must accept the provider's answers at least as
 * often as it accepted the built-in's on the same tasks -- the evaluator's recorded verdict, not the final one, which
 * also weighed run state a replay does not have. It certifies only on that report, which becomes the certificate's
 * evidence; a refusal is recorded too, with its report.
 */
@Slf4j
@Component
@StateHolder(value = StateBucket.DERIVED_DO_NOT_RESTORE,
        note = "the certification running now and the last report: the journal keeps what was decided")
public class CapabilityCertifier {

    /** Evidence of a certification that did not pass, with its report. */
    public static final EvidenceType REFUSAL = new EvidenceType("autobuilder", "capability-certification-refused", 1);

    /** Fewer recorded tasks than this and nothing can be said about a provider. */
    static final int MINIMUM_TASKS = 3;

    /** Where a replay's scratch trees are made and removed, inside the project. */
    static final String SCRATCH = "meta/capability-certification";

    /** How long a certificate holds before the provider is certified again. */
    static final Duration VALIDITY = Duration.ofDays(30);

    /**
     * What happened on one task. {@code answer}: changes, no-change (changes that leave every file as it was),
     * nothing-to-change, unusable, declined, failed, timed-out. Only changes are built.
     */
    public record TaskResult(String cycle, String answer, List<String> outOfScope, BuildResult build, String verdict,
                             String evaluatorMessage, BuildResult builtInBuild, String builtInEvaluatorVerdict) {
        public TaskResult {
            outOfScope = List.copyOf(outOfScope);
        }

        static TaskResult unbuilt(String cycle, String answer, List<String> outOfScope, CandidateTasks.Historical historical) {
            return new TaskResult(cycle, answer, outOfScope, null, null, null, historical.builtInBuild(),
                    historical.builtInEvaluatorVerdict());
        }

        boolean compiled() {
            return build == BuildResult.COMPILE_OK;
        }

        boolean accepted() {
            return "ACCEPTED".equals(verdict);
        }

        boolean builtInCompiled() {
            return builtInBuild == BuildResult.COMPILE_OK;
        }

        boolean builtInAccepted() {
            return "ACCEPTED".equals(builtInEvaluatorVerdict);
        }
    }

    /** The certifier's report: what it checked, task by task, and what it decided. */
    public record Report(String capability, String implementationDigest, List<TaskResult> tasks, long compiled,
                         long builtInCompiled, long accepted, long builtInAccepted, boolean certified, String reason,
                         Instant at) {
        public Report {
            tasks = List.copyOf(tasks);
        }
    }

    private final ProjectKernel project;
    private final JournalCandidateCapabilities capabilities;
    private final BuildTool build;
    private final CapabilityExecutionProperties config;
    private final com.walpro.autobuilder.agent.evaluation.EvaluationHost evaluation;
    private final com.walpro.autobuilder.analysis.diff.ProjectDiffService diffs;
    private final ExecutorService runner = Executors.newSingleThreadExecutor(r -> {
        var thread = new Thread(r, "capability-certifier");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicReference<String> running = new AtomicReference<>();
    private final AtomicReference<Report> last = new AtomicReference<>();

    public CapabilityCertifier(ProjectKernel project, JournalCandidateCapabilities capabilities, BuildTool build,
                               CapabilityExecutionProperties config,
                               com.walpro.autobuilder.agent.evaluation.EvaluationHost evaluation,
                               com.walpro.autobuilder.analysis.diff.ProjectDiffService diffs) {
        this.project = project;
        this.capabilities = capabilities;
        this.build = build;
        this.config = config;
        this.evaluation = evaluation;
        this.diffs = diffs;
    }

    /** Starts certifying {@code reference} in the background; false when a certification is already running. */
    public boolean start(CapabilityReference reference, int tasks) {
        String name = JournalCandidateCapabilities.key(reference);
        if (!running.compareAndSet(null, name)) return false;
        runner.submit(() -> {
            try {
                certify(reference, tasks);
            } catch (IOException | RuntimeException e) {
                log.warn("T4-MO: certifying {} failed: {}", name, e.getMessage());
                last.set(new Report(name, null, List.of(), 0, 0, 0, 0, false, "the certification failed: " + e.getMessage(),
                        Instant.now()));
            } finally {
                running.set(null);
            }
        });
        return true;
    }

    /** The capability being certified now, if any. */
    public Optional<String> running() {
        return Optional.ofNullable(running.get());
    }

    /** The last report this JVM produced. */
    public Optional<Report> last() {
        return Optional.ofNullable(last.get());
    }

    /** Certifies {@code reference} on at most {@code taskLimit} recorded tasks, newest first; returns the report. */
    public Report certify(CapabilityReference reference, int taskLimit) throws IOException {
        String name = JournalCandidateCapabilities.key(reference);
        var registered = capabilities.registered(reference);
        if (registered.isEmpty()) return refused(name, null, List.of(), "this version is not registered", null);
        if (registered.get().status() == CapabilityStatus.REVOKED || registered.get().status() == CapabilityStatus.RETIRED) {
            return refused(name, null, List.of(), "this version is " + registered.get().status(), null);
        }
        var loaded = capabilities.jars().of(reference);
        if (loaded.isEmpty()) return refused(name, null, List.of(), "no proposed jar of this version is loaded", null);
        var provider = loaded.get().provider();
        var implementation = capabilities.implementation(provider);
        String digest = implementation.digest().value();
        var descriptor = provider.descriptor();
        if (!implementation.digest().equals(registered.get().implementationDigest())
                || !CapabilityDescriptorDigest.of(descriptor).equals(registered.get().descriptorDigest())) {
            return refused(name, digest, List.of(), "the loaded jar is not the one registered", implementation);
        }
        if (!descriptor.provides().contains(AgentCapability.role("evolution"))
                || !descriptor.contracts().contains(CandidateCapability.CONTRACT) || !descriptor.requires().isEmpty()
                || !descriptor.permissions().equals(Set.of(CandidateWrite.ARTIFACT_WRITE))) {
            return refused(name, digest, List.of(), "the provider does not declare the candidate contract this host "
                    + "offers (" + CandidateCapability.CONTRACT.input().version().value() + ")", implementation);
        }
        var scope = Set.copyOf(config.getWritablePaths().getOrDefault(name, List.of()));
        if (scope.isEmpty()) return refused(name, digest, List.of(), "no writable paths are configured for " + name, implementation);
        var tasks = new CandidateTasks(project).historical(taskLimit);
        if (tasks.size() < MINIMUM_TASKS) {
            return refused(name, digest, List.of(), "only " + tasks.size() + " recorded task(s) with the built-in's "
                    + "evaluation; at least " + MINIMUM_TASKS + " are needed", implementation);
        }

        var results = new ArrayList<TaskResult>();
        for (var task : tasks) results.add(replay(provider, task, scope));
        long accepted = results.stream().filter(TaskResult::accepted).count();
        long builtIn = results.stream().filter(TaskResult::builtInAccepted).count();
        var outside = results.stream().filter(result -> !result.outOfScope().isEmpty()).count();
        var broken = results.stream().filter(result -> Set.of("failed", "timed-out").contains(result.answer())).count();
        if (outside > 0) return refused(name, digest, results, outside + " answer(s) wrote outside the provider's scope", implementation);
        if (broken > 0) return refused(name, digest, results, broken + " call(s) failed or ran out of time", implementation);
        if (accepted < builtIn) {
            return refused(name, digest, results, "the evaluator accepted its answers on " + accepted + " of "
                    + results.size() + " tasks, the built-in's on " + builtIn, implementation);
        }
        return certified(reference, name, implementation, descriptor, results);
    }

    private TaskResult replay(CandidateCapability provider, CandidateTasks.Historical historical, Set<String> scope)
            throws IOException {
        var task = historical.task();
        // Inside the project, as the loop's own mutation folders are: the diff reads through the project's files.
        Path work = project.files().resolveSecurePath(SCRATCH + "/" + UUID.randomUUID());
        Path scratch = work.resolve("after");
        Files.createDirectories(scratch);
        try {
            for (var file : historical.files().entrySet()) {
                Path target = scratch.resolve(file.getKey()).normalize();
                if (!target.startsWith(scratch)) continue;
                Files.createDirectories(target.getParent());
                Files.writeString(target, file.getValue());
            }
            var request = new CandidateCapability.Request(task.goal(), task.criteria(), historical.files(), scope,
                    task.divergent(), task.evidence(), task.cycle(), scratch.toString(), task.retry());
            var deadline = Instant.now().plus(provider.longestInvocation());
            var context = new ExecutionContext(InvocationId.random(), ExecutionAttemptId.random(),
                    new GoalId(UUID.nameUUIDFromBytes(task.legacyGoal().getBytes())), new com.walpro.autobuilder.kernel.domain.authority.ActorId(
                    UUID.nameUUIDFromBytes(("certification:" + task.cycle()).getBytes())), deadline,
                    new ResourceBudget(provider.longestInvocation(), Long.MAX_VALUE, Long.MAX_VALUE));
            var call = Executors.newSingleThreadExecutor();
            CapabilityResult<CandidateCapability.Answer> output;
            try {
                output = call.submit(() -> provider.execute(request, context))
                        .get(provider.longestInvocation().toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                return TaskResult.unbuilt(task.cycle(), "timed-out", List.of(), historical);
            } catch (ExecutionException | InterruptedException e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                return TaskResult.unbuilt(task.cycle(), "failed", List.of(), historical);
            } finally {
                call.shutdownNow();
            }
            if (!(output instanceof CapabilityResult.Success<CandidateCapability.Answer> success)) {
                return TaskResult.unbuilt(task.cycle(), "declined", List.of(), historical);
            }
            return switch (success.output()) {
                case CandidateCapability.NothingToChange nothing ->
                        TaskResult.unbuilt(task.cycle(), "nothing-to-change", List.of(), historical);
                case CandidateCapability.Unusable unusable ->
                        TaskResult.unbuilt(task.cycle(), "unusable", List.of(), historical);
                case CandidateCapability.Changes changes -> applied(task, changes, scope, scratch, historical);
            };
        } finally {
            delete(work);
        }
    }

    private TaskResult applied(CandidateTasks.Task task, CandidateCapability.Changes changes, Set<String> scope,
                               Path scratch, CandidateTasks.Historical historical) throws IOException {
        var outside = new ArrayList<String>();
        changes.writes().forEach(write -> { if (!scope.contains(write.path())) outside.add(write.path()); });
        changes.deletes().forEach(path -> { if (!scope.contains(path)) outside.add(path); });
        if (!outside.isEmpty()) return TaskResult.unbuilt(task.cycle(), "changes", outside, historical);
        // An answer that leaves every file as it was has not done the task, whatever it builds to (field check
        // 2026-12-14: a provider writing pom.xml back unchanged "compiled" on 5 of 5 tasks).
        boolean changesSomething = changes.writes().stream()
                        .anyMatch(write -> !write.content().equals(historical.files().get(write.path())))
                || changes.deletes().stream().anyMatch(historical.files()::containsKey);
        if (!changesSomething) return TaskResult.unbuilt(task.cycle(), "no-change", List.of(), historical);
        // The tree before, kept beside the changed one: the loop's diff is taken between the two.
        Path before = scratch.resolveSibling("before");
        Files.createDirectories(before);
        try {
            copy(scratch, before);
            for (var write : changes.writes()) {
                Path target = scratch.resolve(write.path()).normalize();
                Files.createDirectories(target.getParent());
                Files.writeString(target, write.content());
            }
            for (var path : changes.deletes()) Files.deleteIfExists(scratch.resolve(path).normalize());
            var outcome = build.executeIn(scratch.toString(), "certification-" + task.cycle(), null);
            if (outcome.result() != BuildResult.COMPILE_OK) {
                return new TaskResult(task.cycle(), "changes", List.of(), outcome.result(), null, null,
                        historical.builtInBuild(), historical.builtInEvaluatorVerdict());
            }
            var diff = diffs.computeDiff(scratch, before, Set.copyOf(changes.deletes()));
            var context = com.walpro.autobuilder.run.CycleContextData.builder()
                    .cycleName("certification-" + task.cycle())
                    .currentGoalId(task.legacyGoal()).currentGoalDescription(task.goal())
                    .currentSubGoalId(task.legacyGoal()).currentSubGoalDescription(task.goal())
                    .currentSubGoalCriteria(task.criteria())
                    .previousOutput(historical.files()).projectDiff(diff).buildOutcome(outcome).build();
            var judged = evaluation.evaluate(context).outcome();
            return new TaskResult(task.cycle(), "changes", List.of(), outcome.result(),
                    judged.mutationState() == null ? null : judged.mutationState().name(), judged.feedbackMessage(),
                    historical.builtInBuild(), historical.builtInEvaluatorVerdict());
        } finally {
            delete(before);
        }
    }

    private static void copy(Path from, Path to) throws IOException {
        try (Stream<Path> walk = Files.walk(from)) {
            for (Path path : walk.toList()) {
                Path target = to.resolve(from.relativize(path).toString());
                if (Files.isDirectory(path)) Files.createDirectories(target);
                else Files.copy(path, target);
            }
        }
    }

    private Report certified(CapabilityReference reference, String name, JournalCandidateCapabilities.Implementation implementation,
                             com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor descriptor,
                             List<TaskResult> results) throws IOException {
        var now = Instant.now();
        var report = report(name, implementation.digest().value(), results, true,
                "the evaluator accepted its answers on " + results.stream().filter(TaskResult::accepted).count()
                        + " of " + results.size() + " tasks, the built-in's on "
                        + results.stream().filter(TaskResult::builtInAccepted).count() + "; every answer inside its scope", now);
        var certifier = capabilities.hostActor("capability-certifier", "Capability certifier", ActorType.SERVICE,
                CapabilityCommandHandlers.CERTIFY, reference);
        var evidence = new Evidence(EvidenceId.random(), CapabilityCommandHandlers.CERTIFICATION_REPORT,
                new EvidenceSubject.CapabilitySubject(reference),
                Map.of(implementation.artifact().id(), implementation.artifact().version()), certifier, Optional.empty(),
                capabilities.storeContent(json(report), "application/json"), now);
        var result = capabilities.govern(new Certify(new CommandMetadata(UUID.randomUUID(), project.projectId(), null,
                        capabilities.journalRevision(), now), reference, implementation.digest(),
                        CapabilityDescriptorDigest.of(descriptor), evidence, now.plus(VALIDITY)),
                new AuthorityContext(certifier, now, "capability-certification"));
        if (result instanceof SubmissionResult.Denied denied) {
            return refused(name, implementation.digest().value(), results,
                    "the journal refused the certificate: " + denied.rejection().violations(), implementation);
        }
        log.info("T4-MO: {} certified -- {}", name, report.reason());
        last.set(report);
        return report;
    }

    private Report refused(String name, String digest, List<TaskResult> results, String reason,
                           JournalCandidateCapabilities.Implementation implementation) throws IOException {
        var report = report(name, digest, results, false, reason, Instant.now());
        if (implementation != null) {
            var reference = capabilities.jars().loaded().stream().map(loaded -> loaded.provider().descriptor().reference())
                    .filter(candidate -> JournalCandidateCapabilities.key(candidate).equals(name)).findFirst();
            if (reference.isPresent()) {
                var certifier = capabilities.hostActor("capability-certifier", "Capability certifier", ActorType.SERVICE,
                        CapabilityCommandHandlers.CERTIFY, reference.get());
                capabilities.recordEvidence(new Evidence(EvidenceId.random(), REFUSAL,
                        new EvidenceSubject.CapabilitySubject(reference.get()),
                        Map.of(implementation.artifact().id(), implementation.artifact().version()), certifier,
                        Optional.empty(), capabilities.storeContent(json(report), "application/json"), report.at()));
            }
        }
        log.info("T4-MO: {} not certified -- {}", name, reason);
        last.set(report);
        return report;
    }

    private static Report report(String name, String digest, List<TaskResult> results, boolean certified, String reason,
                                 Instant at) {
        return new Report(name, digest, results, results.stream().filter(TaskResult::compiled).count(),
                results.stream().filter(TaskResult::builtInCompiled).count(),
                results.stream().filter(TaskResult::accepted).count(),
                results.stream().filter(TaskResult::builtInAccepted).count(), certified, reason, at);
    }

    private static byte[] json(Report report) throws IOException {
        return KernelPersistenceJson.createMapper().writerWithDefaultPrettyPrinter().writeValueAsBytes(report);
    }

    private static void delete(Path directory) {
        try (Stream<Path> walk = Files.walk(directory)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        } catch (IOException e) {
            log.debug("T4-MO: scratch {} not removed: {}", directory, e.getMessage());
        }
    }
}
