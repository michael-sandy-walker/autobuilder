package com.walpro.autobuilder.build;

import com.walpro.autobuilder.capability.api.VerificationCapability;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.port.CapabilityRunner;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/** The gates' way to the verifier: asked for a look, or as an attempt where a closure or an acceptance rests on it. */
@Component
public class TreeVerification {

    private final VerificationCapability verifier;
    private final CapabilityRunner runner;

    public TreeVerification(VerificationCapability verifier, CapabilityRunner runner) {
        if (!verifier.descriptor().contracts().contains(VerificationCapability.CONTRACT)) {
            throw new IllegalArgumentException("Verifier " + verifier.descriptor().reference()
                    + " does not answer the verification contract " + VerificationCapability.CONTRACT);
        }
        this.verifier = verifier;
        this.runner = runner;
    }

    /** The verifier's answer, recorded nowhere: nothing rests on it. */
    VerificationCapability.Answer look(VerificationCapability.Request request) {
        var withheld = withheld();
        if (withheld.isPresent()) return new VerificationCapability.NotMeasured(withheld.get());
        return ask(CapabilityRunner.unrecorded(), request, new CapabilityRunner.Scope(request.cycle(), List.of()));
    }

    /** The verifier's answer, an attempt for {@code scope}'s goal. */
    VerificationCapability.Answer decide(VerificationCapability.Request request, CapabilityRunner.Scope scope) {
        return ask(runner, request, scope);
    }

    /** Why the project journal does not let the verifier be asked, as after a revocation; empty when it does. */
    public Optional<String> withheld() {
        return runner.withheld(verifier);
    }

    private VerificationCapability.Answer ask(CapabilityRunner asked, VerificationCapability.Request request,
                                              CapabilityRunner.Scope scope) {
        return switch (asked.run(verifier, request, scope, answer -> !(answer instanceof VerificationCapability.NotMeasured))) {
            case CapabilityResult.Success<VerificationCapability.Answer> success -> success.output();
            case CapabilityResult.Failure<VerificationCapability.Answer> failure ->
                    new VerificationCapability.NotMeasured(failure.explanation());
        };
    }
}
