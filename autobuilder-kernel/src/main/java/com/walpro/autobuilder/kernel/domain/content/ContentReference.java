package com.walpro.autobuilder.kernel.domain.content;

public record ContentReference(
        ContentId id,
        String mediaType,
        long sizeBytes
) {

    public ContentReference {
        if (sizeBytes < 0) {
            throw new IllegalArgumentException(
                    "Invalid content size"
            );
        }
    }

    public ContentDigest digest() {
        return id.value();
    }
}