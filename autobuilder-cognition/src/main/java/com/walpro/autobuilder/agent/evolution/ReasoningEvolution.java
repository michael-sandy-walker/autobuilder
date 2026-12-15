package com.walpro.autobuilder.agent.evolution;

import com.walpro.autobuilder.capability.api.CandidateCapability;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.kernel.domain.capability.CandidateWrite;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityType;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.settings.CapabilityExecutionProperties;
import com.walpro.autobuilder.util.HashingUtils;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;

/**
 * T4-MO slice 4: the built-in's evolution with the model reasoning before it answers -- same prompts, same checks,
 * same parser; only the reasoning effort of the evolution call differs (the user, 2026-12-14: one model fits the GPU,
 * so the second provider is a setting of the loaded model, not a second model). Unlike the built-in it is not installed
 * by itself: it is proposed, certified and promoted like any provider, and the operator can withdraw it.
 *
 * <p>Switched off ({@code autobuilder.kernel.capability-execution.reasoning-evolution.enabled: false}) it is not in the
 * application at all, so the loop never asks it, even when promoted.
 */
@Component
@ConditionalOnProperty(prefix = "autobuilder.kernel.capability-execution.reasoning-evolution", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class ReasoningEvolution implements CandidateCapability {

    public static final CapabilityId ID = new CapabilityId("autobuilder", "evolution-reasoning");

    private final BuiltInEvolution builtIn;
    private final String effort;
    private volatile CapabilityVersion version;

    public ReasoningEvolution(BuiltInEvolution builtIn, CapabilityExecutionProperties config) {
        this.builtIn = builtIn;
        this.effort = config.getReasoningEvolution().getEffort();
    }

    @Override
    public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new CapabilityReference(ID, version()),
                "Autobuilder's evolution model, reasoning at effort " + effort,
                Set.of(new CapabilityType("autobuilder", "evolution", 1)), Set.of(), Set.of(CONTRACT),
                Set.of(CandidateWrite.ARTIFACT_WRITE));
    }

    @Override
    public Duration longestInvocation() {
        return builtIn.longestInvocation();
    }

    @Override
    public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
        return builtIn.answer(request, effort);
    }

    /**
     * This class, the built-in's version and the effort: a new build of either class, or another effort, is a new
     * version, which needs its own certificate and promotion.
     */
    private CapabilityVersion version() {
        if (version == null) {
            var resource = "/" + ReasoningEvolution.class.getName().replace('.', '/') + ".class";
            try (var bytes = ReasoningEvolution.class.getResourceAsStream(resource)) {
                if (bytes == null) throw new IllegalStateException("Cannot read " + resource);
                var own = HashingUtils.hashBytesSha256(bytes.readAllBytes());
                version = new CapabilityVersion(HashingUtils.hashBytesSha256((own + "|" + builtIn.version().value()
                        + "|" + effort).getBytes(StandardCharsets.UTF_8)).substring(0, 16));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return version;
    }
}
