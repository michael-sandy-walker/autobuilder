package com.walpro.autobuilder.kernel.persistence;

import com.walpro.autobuilder.kernel.domain.content.ContentReference;

import java.io.InputStream;

public interface ArtifactStore {

    ContentReference store(
            InputStream content,
            String mediaType
    );

    InputStream retrieve(
            ContentReference reference
    );

    boolean exists(
            ContentReference reference
    );
}