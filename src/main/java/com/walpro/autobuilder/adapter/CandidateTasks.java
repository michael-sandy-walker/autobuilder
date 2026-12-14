package com.walpro.autobuilder.adapter;

import com.walpro.autobuilder.capability.api.CandidateCapability;
import com.walpro.autobuilder.kernel.event.mutation.MutationEvaluationObserved;
import com.walpro.autobuilder.persistence.KernelPersistenceJson;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.run.build.BuildResult;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * T4-MO: the historical tasks a candidate provider is certified on. Each time the loop asks for a candidate, the task
 * is recorded -- the goal and criteria the providers were given, what the loop observed (the evidence sections), and
 * the journal revision whose published files were the project then. What the built-in made of it is read from the
 * journal afterwards: the evaluation it recorded for that cycle, with its build result. Only tasks with such an
 * evaluation are offered, so every task has a bar.
 */
@Slf4j
public class CandidateTasks {

    /** Where the tasks are kept, relative to the project. */
    public static final String DIRECTORY = "meta/capability-tasks";

    /** One request, as the providers were asked it. */
    public record Task(String cycle, String legacyGoal, String goal, List<String> criteria,
                       List<CandidateCapability.Section> evidence, boolean divergent, boolean retry,
                       long journalRevision, Instant recordedAt) {
        public Task {
            criteria = List.copyOf(criteria);
            evidence = List.copyOf(evidence);
        }
    }

    /**
     * A task with the project's files at its revision and the built-in's outcome on it: its build, the evaluator's
     * verdict on its answer, and the final verdict after the host's own checks.
     */
    public record Historical(Task task, Map<String, String> files, BuildResult builtInBuild, String builtInEvaluatorVerdict,
                             String builtInVerdict) {}

    private final FileService files;
    private final ProjectKernel project;

    public CandidateTasks(ProjectKernel project) {
        this.files = project.files();
        this.project = project;
    }

    /** Records the task the loop is about to ask about; a failure costs the record, never the request. */
    public void record(Task task) {
        try {
            files.createDirectories(DIRECTORY);
            files.writeString(DIRECTORY + "/" + task.cycle() + ".json",
                    KernelPersistenceJson.createMapper().writerWithDefaultPrettyPrinter().writeValueAsString(task));
        } catch (IOException | RuntimeException e) {
            log.warn("T4-MO: the task of {} was not recorded: {}", task.cycle(), e.getMessage());
        }
    }

    /**
     * The newest {@code limit} recorded tasks the built-in was evaluated on, newest first, each with the project's
     * files at its revision. A task whose revision the journal no longer replays is left out.
     */
    public List<Historical> historical(int limit) throws IOException {
        var evaluations = builtInEvaluations();
        var out = new ArrayList<Historical>();
        for (Task task : recorded()) {
            if (out.size() >= limit) break;
            var evaluation = evaluations.get(task.cycle());
            if (evaluation == null) continue;
            try {
                var view = project.viewAt(task.journalRevision());
                out.add(new Historical(task, project.publishedFileContents(view), evaluation.build(),
                        evaluation.evaluatorVerdict(), evaluation.verdict()));
            } catch (IOException e) {
                log.debug("T4-MO: task {} left out: {}", task.cycle(), e.getMessage());
            }
        }
        return out;
    }

    /** Every recorded task, newest first. */
    List<Task> recorded() throws IOException {
        Path directory = files.resolveSecurePath(DIRECTORY);
        if (!Files.isDirectory(directory)) return List.of();
        var mapper = KernelPersistenceJson.createMapper();
        var tasks = new ArrayList<Task>();
        try (Stream<Path> entries = Files.list(directory)) {
            for (Path entry : entries.filter(path -> path.toString().endsWith(".json")).toList()) {
                try {
                    tasks.add(mapper.readValue(Files.readAllBytes(entry), Task.class));
                } catch (IOException e) {
                    log.debug("T4-MO: unreadable task {}: {}", entry, e.getMessage());
                }
            }
        }
        tasks.sort(Comparator.comparing(Task::recordedAt).reversed());
        return tasks;
    }

    private record Evaluation(BuildResult build, String evaluatorVerdict, String verdict) {}

    /** The evaluation the journal recorded for each cycle's candidate, by cycle. */
    private Map<String, Evaluation> builtInEvaluations() throws IOException {
        var out = new HashMap<String, Evaluation>();
        if (project.journal().readAfter(0, 1).isEmpty()) return out;
        var mapper = KernelPersistenceJson.createMapper();
        var builtInExecutors = new java.util.HashSet<com.walpro.autobuilder.kernel.domain.authority.ActorId>();
        var state = project.view().state();
        state.capabilities().values().stream()
                .filter(capability -> capability.descriptor().reference().id().equals(
                        com.walpro.autobuilder.agent.evolution.BuiltInEvolution.ID))
                .forEach(capability -> builtInExecutors.add(capability.executor()));
        for (var event : project.journal().parse(project.journal().readBytes())) {
            if (!(event.payload() instanceof MutationEvaluationObserved observed)) continue;
            // A jar provider's own candidates are not the built-in's bar.
            if (state.capabilities().values().stream().anyMatch(capability ->
                    capability.executor().equals(observed.proposal().proposer())
                            && !builtInExecutors.contains(capability.executor()))) continue;
            try (var bytes = project.contentStore().retrieve(observed.evidence().payload())) {
                var evaluation = mapper.readValue(bytes.readAllBytes(), EvaluationRecorder.Observation.class);
                out.putIfAbsent(observed.legacyCycle(), new Evaluation(
                        evaluation.build() == null ? null : evaluation.build().result(),
                        Optional.ofNullable(evaluation.modelOutcome()).map(model -> model.mutationState())
                                .map(Enum::name).orElse(null),
                        Optional.ofNullable(evaluation.verdict()).map(Enum::name).orElse(null)));
            }
        }
        return out;
    }
}
