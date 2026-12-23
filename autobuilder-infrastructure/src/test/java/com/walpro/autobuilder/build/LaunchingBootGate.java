package com.walpro.autobuilder.build;

import com.walpro.autobuilder.port.CapabilityRunner;
import com.walpro.autobuilder.structure.EndpointSurfaceQuery;
import com.walpro.autobuilder.structure.SpecEndpointBehaviourQuery;

import java.util.List;
import java.util.Optional;

/** The boot gate over the built-in verifier and a launcher of its own: the whole start check, nothing recorded. */
class LaunchingBootGate extends BootGate {

    final ArtifactLauncher launcher;

    LaunchingBootGate(boolean enabled, String command, String portEnvVar, long readinessTimeoutMs, long requestTimeoutMs,
                      BuildExecutor builds, EndpointSurfaceQuery endpoints) {
        this(enabled, builds, new ArtifactLauncher(command, portEnvVar, readinessTimeoutMs, requestTimeoutMs, endpoints));
    }

    private LaunchingBootGate(boolean enabled, BuildExecutor builds, ArtifactLauncher launcher) {
        super(enabled, builds, new TreeVerification(new BuiltInVerifier("", "", builds, launcher, null), CapabilityRunner.unrecorded()));
        this.launcher = launcher;
    }

    void setCriterionProbeSynthesizer(CriterionProbeSynthesizer synthesizer) {
        launcher.setCriterionProbeSynthesizer(synthesizer);
    }

    void setSpecBehaviourQuery(SpecEndpointBehaviourQuery query) {
        launcher.setSpecBehaviourQuery(query);
    }

    Optional<String> verifyBootsAndServes(String cycleId, String specText) {
        return verifyBootsAndServes(cycleId, specText, List.of());
    }

    /** What the look refuted, as its one sentence. */
    Optional<String> verifyBootsAndServes(String cycleId, String specText, List<String> criteria) {
        return verifyBootsAndServes(cycleId, specText, criteria, false);
    }

    Optional<String> verifyBootsAndServes(String cycleId, String specText, List<String> criteria, boolean allowModelFallback) {
        return observeBootsAndServes(cycleId, specText, criteria, allowModelFallback).refutation()
                .map(com.walpro.autobuilder.run.goal.ClaimRefutation::description);
    }
}
