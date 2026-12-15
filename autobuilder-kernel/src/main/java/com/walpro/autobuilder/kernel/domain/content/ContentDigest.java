package com.walpro.autobuilder.kernel.domain.content;

public record ContentDigest(
        String algorithm,
        String value
) {

    public ContentDigest {
        if (algorithm == null || algorithm.isBlank()
                || value == null || value.isBlank()) {

            throw new IllegalArgumentException(
                    "Invalid content digest"
            );
        }
    }
}