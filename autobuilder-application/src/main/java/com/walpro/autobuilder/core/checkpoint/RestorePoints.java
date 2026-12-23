package com.walpro.autobuilder.core.checkpoint;

import com.walpro.autobuilder.platform.RunIdentityService;
import com.walpro.autobuilder.run.checkpoint.CheckpointRecord;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The points the run can go back to, described for the operator who chooses one.
 *
 * <p>Owns nothing. Reads the restorable points ({@link RewindService}), where the loop stands and what each point holds
 * ({@link CheckpointService}), and which run this is. Commands nothing: going back is the run coordinator's.
 */
@Service
@RequiredArgsConstructor
public class RestorePoints {

    private final RewindService rewindService;
    private final CheckpointService checkpointService;
    private final RunIdentityService runIdentityService;

    /** The restorable points, newest first. */
    public List<CheckpointRecord> available() {
        return rewindService.available();
    }

    /** Every restorable point with what returning to it means, and the point the loop's state corresponds to now. */
    public Map<String, Object> readout() {
        // The loop's position: after a rewind it is NOT the newest point, and this is the only
        // place that says so. Empty on a fresh JVM until its first checkpoint; the UI then treats
        // the newest point as the position, which is right in that case.
        var position = checkpointService.position();
        String hereCycle = position.map(CheckpointService.Position::cycleId).orElse(null);
        List<Map<String, Object>> points = new ArrayList<>();
        for (var record : rewindService.available()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("cycleId", record.cycleId());
            row.put("at", String.valueOf(record.at()));
            row.put("merged", record.merged());
            row.put("currentSubGoalId", record.currentSubGoalId());
            row.put("goalTransitionSeq", record.goalTransitionSeq());
            row.put("holders", record.holders().size());
            // T4-DQ: which run and lineage the point belongs to. Checkpoints are run-scoped and
            // cleared on reset and on resume, so today this is one run — but the grouping is a
            // fact about the data rather than a guess, and it stops the UI implying otherwise.
            row.put("runId", record.runId());
            row.put("lineageId", record.lineageId());
            row.put("verified", record.fingerprint() != null);
            // Whether the point belongs to the run now in progress, so the UI can mark the ones
            // that will restore from an archived tree rather than from this run's own snapshot.
            row.put("current", Objects.equals(record.runId(), runIdentityService.runId()));
            // Whether it predates a reset. Returning to such a point adopts work from a lineage the
            // loop no longer continues, which is a bigger step than crossing a run boundary and so
            // is named separately rather than folded into "earlier run".
            row.put("sameLineage",
                    Objects.equals(record.lineageId(), runIdentityService.lineageId()));
            // The point the loop's state currently corresponds to — where "continue" continues from.
            row.put("here", record.cycleId().equals(hereCycle));
            // Restorable and continuable are different facts. A point whose root goal was already
            // settled restores perfectly and then halts on the next cycle, so it is shown with what
            // it will do rather than hidden — a person may deliberately want the finished state.
            row.put("continuable", checkpointService.canContinueFrom(record));
            row.put("rootGoalStatus", checkpointService.rootGoalStatusAt(record)
                    .map(Enum::name).orElse(null));
            // Whether the point carries the cycle context it was taken with. Without it the
            // rewind settles from the current context, so streaks and relayed observations
            // describe the path being backed out of rather than the one being returned to.
            row.put("carriedContext", checkpointService.hasCarriedContext(record));
            points.add(row);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("count", points.size());
        body.put("checkpoints", points);
        position.ifPresent(pos -> {
            Map<String, Object> at = new LinkedHashMap<>();
            at.put("cycleId", pos.cycleId());
            at.put("since", String.valueOf(pos.since()));
            at.put("rewound", pos.rewound());
            at.put("fromCycleId", pos.fromCycleId());
            body.put("position", at);
        });
        return body;
    }
}
