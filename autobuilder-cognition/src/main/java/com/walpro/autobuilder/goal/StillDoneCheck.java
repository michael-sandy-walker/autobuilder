package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.capability.api.StillDoneCapability;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.port.CapabilityRunner;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * T1-GV: an intent (the person's words) said to use a type that is no longer in the project (data/gradient-flower-field:
 * the merge moved the gradient drawing into {@code FlowerFieldCanvas} and deleted {@code RainbowFrame}). Structure cannot
 * answer for a type that is gone, so this asks whether what it did is still done. A closure rests on it, so each question
 * is an attempt. The caller checks that the named file exists.
 */
@Slf4j
@Service
public class StillDoneCheck {

    /**
     * T1-GV: what a removed type did, still done or not. {@code DONE}: the behaviour is in the project's code and
     * reached; {@code where} names the file. {@code GONE}: it is not. {@code UNKNOWN}: the question could not be asked
     * or its answer not read -- never read as done.
     */
    public enum StillDone { DONE, GONE, UNKNOWN }

    /** The verdict, the file the model names for a {@code DONE} (null otherwise), and its one-sentence reason. */
    public record StillDoneVerdict(StillDone verdict, String where, String reason) {
    }

    private final StillDoneCapability judge;
    private final CapabilityRunner runner;

    public StillDoneCheck(StillDoneCapability judge, CapabilityRunner runner) {
        if (!judge.descriptor().contracts().contains(StillDoneCapability.CONTRACT)) {
            throw new IllegalArgumentException("Judge " + judge.descriptor().reference()
                    + " does not answer the still-done contract " + StillDoneCapability.CONTRACT);
        }
        this.judge = judge;
        this.runner = runner;
    }

    /** @param original the type as it was; {@code code} the project's code now, by path */
    public StillDoneVerdict stillDone(CapabilityRunner.Scope scope, String type, String intent, String original,
                                      Map<String, String> code) {
        var request = new StillDoneCapability.Request(type, intent, original, code, scope.cycle());
        String why;
        switch (runner.run(judge, request, scope, answer -> answer instanceof StillDoneCapability.Judged)) {
            case CapabilityResult.Failure<StillDoneCapability.Answer> failure -> why = failure.explanation();
            case CapabilityResult.Success<StillDoneCapability.Answer> success -> {
                if (success.output() instanceof StillDoneCapability.Judged judged) {
                    return new StillDoneVerdict(judged.done() ? StillDone.DONE : StillDone.GONE,
                            judged.done() ? judged.where() : null, judged.reason());
                }
                why = ((StillDoneCapability.Unusable) success.output()).reason();
            }
        }
        log.warn("T1-GV: whether {} is still done was not answered ({})", type, why);
        return new StillDoneVerdict(StillDone.UNKNOWN, null, "");
    }
}
