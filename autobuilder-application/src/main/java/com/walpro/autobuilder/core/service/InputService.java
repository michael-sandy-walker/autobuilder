package com.walpro.autobuilder.core.service;

import com.walpro.autobuilder.core.coldread.StatedInputService;
import com.walpro.autobuilder.core.lifecycle.RootConvergenceTracker;
import com.walpro.autobuilder.core.merge.CapabilityImportService;
import com.walpro.autobuilder.core.merge.ProjectInputService;
import com.walpro.autobuilder.goal.InputComparison;
import com.walpro.autobuilder.goal.purpose.PurposeService;
import com.walpro.autobuilder.run.goal.InputEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

/**
 * T4-MC step 7 (T4-ML's {@code InputService}): the project's inputs as commands between cycles. Each takes the run lock,
 * so it cannot interleave with a cycle; each writes a point afterwards, so a Continue finds the project as the command
 * left it. Bringing in a project and stating an input are {@link ProjectInputService}'s and {@link StatedInputService}'s;
 * what this adds is the lock, the point, the convergence brake told that an input arrived, and the run resumed when an
 * import is kept, cancelled or decided.
 *
 * <p>Owns nothing. Reads the imports, their progress and their open conflicts. Commands the run through
 * {@link RunCoordinator} and the inputs through the two services above.
 */
@Service
@RequiredArgsConstructor
public class InputService {

    private final RunCoordinator run;
    private final ProjectInputService projectInputs;
    private final StatedInputService statedInputs;
    private final RootConvergenceTracker rootConvergenceTracker;
    private final PurposeService purposeService;
    private final CapabilityImportService capabilityImports;

    /**
     * T4-EC slice 4: a project brought in between cycles. T4-EG: it lands pending, and the loop holds until it is kept
     * (then goes on from the new state) or cancelled.
     */
    public ProjectInputService.Report bringInput(ProjectInputService.Request request) throws IOException {
        run.lockForCommand();
        try {
            var report = projectInputs.bring(request);
            run.pointOutsideACycle("an input was brought in");
            return report;
        } finally {
            run.release();
        }
    }

    /** T4-EI: the capabilities chosen in {@code importId} brought in as an import, which waits pending like any other. */
    public ProjectInputService.Report bringCapabilities(String importId) throws IOException {
        var report = bringInput(capabilityImports.request(importId));
        capabilityImports.landed(importId, report.inputId());
        return report;
    }

    /**
     * T4-ES: the project's next input, stated in words. It lands at once (it moves no file): the loop goes on from the
     * goal tree as it then stands.
     */
    public StatedInputService.Report takeStatedInput(String text, String by) throws IOException {
        run.lockForCommand();
        try {
            var report = statedInputs.take(text, by);
            rootConvergenceTracker.inputArrived();
            run.pointOutsideACycle("an input was stated");
            return report;
        } finally {
            run.release();
        }
    }

    /** T4-EG: a pending import cancelled. */
    public InputEvent cancelInput(String id, String by) throws IOException {
        run.lockForCommand();
        try {
            var event = projectInputs.cancel(id, by);
            rootConvergenceTracker.inputArrived();
            run.resumeAfterInput();
            run.pointOutsideACycle("an import was cancelled");
            return event;
        } finally {
            run.release();
        }
    }

    /**
     * T4-EC slice 5: a conflict of a pending import decided -- T4-ED with the operator's own resolution for an
     * {@code own} decision, T4-EY with whose words the decision is (the model's suggestion taken unedited, or the
     * operator's), T1-GX with the side an own merge of a file both projects have starts from (null: a combination).
     */
    public InputEvent decideConflict(String id, String decision, String by, String resolution, Boolean suggested,
                                     String base) throws IOException {
        run.lockForCommand();
        try {
            var event = projectInputs.decide(id, decision, by, resolution, suggested, base);
            run.resumeAfterInput();
            run.pointOutsideACycle("a conflict was decided");
            return event;
        } finally {
            run.release();
        }
    }

    /**
     * T4-EY: a decision of a pending import opened again (T4-ML: it took only the input service's own monitor, and
     * wrote no point, so a Continue found the decision still made).
     */
    public InputEvent reopenConflict(String id, String by) throws IOException {
        run.lockForCommand();
        try {
            var event = projectInputs.reopen(id, by);
            run.pointOutsideACycle("a conflict decision was reopened");
            return event;
        } finally {
            run.release();
        }
    }

    /** T4-EG: a pending import kept; the project is continued from here. */
    public InputEvent keepInput(String id, String by) {
        run.lockForCommand();
        try {
            var event = projectInputs.keep(id, by);
            // Kept, it is the project: the loop goes on from the new state, a finished project included.
            rootConvergenceTracker.inputArrived();
            run.resumeAfterInput();
            run.pointOutsideACycle("an import was kept");
            return event;
        } finally {
            run.release();
        }
    }

    // ---- reads: no lock, nothing written ---------------------------------------------------------------------

    /** Every project brought in and not taken back out, kept or pending. */
    public List<ProjectInputService.Import> imports() {
        return projectInputs.imports();
    }

    /** The imports that wait to be kept or cancelled. */
    public List<ProjectInputService.Import> pending() {
        return projectInputs.pending();
    }

    /** Where the input under way stands; empty when none is. */
    public Optional<ProjectInputService.Progress> progress() {
        return projectInputs.progress();
    }

    /** What waits for a decision. */
    public List<InputEvent> openConflicts() {
        return purposeService.openConflicts();
    }

    /** The ways an open conflict can be resolved, each with what it changes: the model's advice, nothing decided. */
    public List<InputComparison.Option> options(String conflictId) {
        return projectInputs.options(conflictId);
    }

    /** An import's decisions checked against each other and the project's; asks the model once per pair. */
    public ProjectInputService.Contradictions contradictions(String inputId) {
        return projectInputs.contradictions(inputId);
    }
}
