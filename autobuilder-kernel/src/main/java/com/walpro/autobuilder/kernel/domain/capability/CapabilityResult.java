package com.walpro.autobuilder.kernel.domain.capability;

import com.walpro.autobuilder.kernel.domain.content.ContentReference;

import java.util.List;
import java.util.Map;

/**
 * Reports the outcome of executing work. The proposed runtime interpreter would
 * translate relevant results into kernel commands for a separate decision.
 */
public sealed interface CapabilityResult<O> {

    record Success<O>(
            O output,
            List<ContentReference> producedArtifacts,
            Map<String, String> diagnostics
    ) implements CapabilityResult<O> {

        public Success {
            producedArtifacts =
                    List.copyOf(producedArtifacts);

            diagnostics = Map.copyOf(diagnostics);
        }
    }

    record Failure<O>(
            String errorCode,
            String explanation,
            boolean retryable
    ) implements CapabilityResult<O> {}
}