package com.walpro.autobuilder.adapter;

import com.walpro.autobuilder.run.evaluation.EvaluationOutcome;
import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
import com.walpro.autobuilder.build.BuildToolProbeProperties;
import com.walpro.autobuilder.build.FileRoleClassifier;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.core.service.merge.FileVariantCollector;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalType;
import com.walpro.autobuilder.kernel.decision.SubmissionResult;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactRevision;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.model.GoalProgressState;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import com.walpro.autobuilder.persistence.FileContentStore;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * A real project journal for merge tests: candidates are recorded as accepted against the tree under {@code output/}
 * as it stands when {@link #accept} is called, and the merge selects them from the journal as production does
 * (T4-MH: the journal is the merge's only selection).
 */
public final class JournalCandidateFixture {
    private static final String GOAL = "root";

    private final FileService files;
    private final ProjectKernel kernel;
    private final CandidateRecords observations;
    private final JournalContributors contributors;
    private final CandidateManifestCapture capture;
    private boolean opened;

    private JournalCandidateFixture(FileService files) throws IOException {
        this.files = files;
        this.kernel = ProjectKernelFixture.legacyKernel(files);
        this.observations = new CandidateRecords(files);
        this.contributors = new JournalContributors(kernel);
        this.capture = new CandidateManifestCapture(new FileContentStore(observations.storageDirectory().resolve("content")));
    }

    public static JournalCandidateFixture open(FileService files) throws IOException {
        return new JournalCandidateFixture(files);
    }

    /** A merge observer that records into this journal. */
    public MergeRecorder mergeObserver() {
        var merges = new MergeRecorder(files, observations, contributors);
        return merges;
    }

    /** The fenced publisher over this journal: the only way a merge reaches the live tree. */
    public KernelArtifactPublisher publisher() {
        return new KernelArtifactPublisher(kernel, files, new FileRoleClassifier(new BuildToolProbeProperties()), contributors);
    }

    /** Gives a merge agent this journal's observer and publisher. */
    public <T> T wire(T mergeAgent) {
        ReflectionTestUtils.setField(mergeAgent, "kernelMergeObserver", mergeObserver());
        ReflectionTestUtils.setField(mergeAgent, "kernelPublisher", publisher());
        return mergeAgent;
    }

    /** A collector that selects from this journal. */
    public FileVariantCollector collector(com.walpro.autobuilder.platform.FileService files) {
        return new FileVariantCollector(files, contributors);
    }

    public MutationId accept(String cycle, Map<String, String> writes) throws IOException {
        return accept(cycle, writes, Set.of());
    }

    /**
     * Records an accepted candidate of {@code cycle} with these writes and deletions over the current output tree. The
     * journal is opened on the first candidate, so it imports the tree the test laid out before it.
     */
    public MutationId accept(String cycle, Map<String, String> writes, Set<String> deletions) throws IOException {
        return accept(cycle, writes, deletions, BuildResult.COMPILE_OK);
    }

    /** As above, the candidate's build ending with {@code build} -- the built-in's bar a certification compares with. */
    public MutationId accept(String cycle, Map<String, String> writes, Set<String> deletions, BuildResult build)
            throws IOException {
        if (!opened) {
            kernel.open(GOAL, "Objective", List.of(goal()));
            opened = true;
        }
        var projectId = observations.projectId();
        var at = Instant.now();
        var base = new LinkedHashMap<String, ArtifactRevision>();
        var candidate = new LinkedHashMap<String, byte[]>();
        for (var path : union(writes.keySet(), deletions)) {
            var live = files.resolveSecurePath("output/" + path);
            if (Files.isRegularFile(live)) {
                base.put(path, capture.captureBaseline(projectId, path, Files.readAllBytes(live), ActorId.random(), at));
            }
        }
        for (var entry : writes.entrySet()) {
            candidate.put(entry.getKey(), entry.getValue().getBytes(StandardCharsets.UTF_8));
        }
        var changes = capture.capture(projectId, base, candidate, ActorId.random(), at).orElseThrow();
        // The attempt has its own id: opening the journal imports the test's mutations/ folders as attempts of their
        // own goals; the merge selects by the evaluated cycle, which stays the cycle's name.
        var observed = new CandidateRecords.Observation(UUID.randomUUID(), projectId, GOAL, "fixture-" + cycle, at,
                Map.copyOf(base), changes, null);
        // A candidate whose build failed is observed and rejected, as in the loop.
        var verdict = build == BuildResult.COMPILE_OK ? MutationAcceptanceState.ACCEPTED : MutationAcceptanceState.REJECTED;
        var evaluation = new EvaluationRecorder.Observation(UUID.randomUUID(), observed.id(), cycle, at,
                new BuildOutcome(build, "", 1, "compile", cycle),
                new EvaluationOutcome(0.9, verdict, GoalProgressState.PROGRESSING,
                        "accepted candidate", null), List.of(),
                verdict, null, new EvaluationRecorder.OriginatingGateObservation(
                "package-gate", EvaluationRecorder.GateStatus.PASSED, null));
        var report = observations.storageDirectory().resolve("evaluation-" + evaluation.id() + ".json");
        observations.writeObservation(report, evaluation);
        var result = new JournalAcceptance(kernel, id -> goal()).record(observed, report);
        if (verdict == MutationAcceptanceState.ACCEPTED && !(result instanceof SubmissionResult.Committed)) {
            throw new IllegalStateException("The journal did not accept the candidate of " + cycle + ": " + result);
        }
        return new MutationId(observed.id());
    }

    public ProjectKernel kernel() {
        return kernel;
    }

    private static GoalEntity goal() {
        return new GoalEntity(GOAL, "Objective", "system", GoalType.GOAL, null);
    }

    private static Set<String> union(Set<String> a, Set<String> b) {
        var all = new java.util.LinkedHashSet<>(a);
        all.addAll(b);
        return all;
    }
}
