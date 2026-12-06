package com.walpro.autobuilder.kernel.persistence;

import com.walpro.autobuilder.kernel.domain.content.ContentReference;

import java.io.InputStream;

/**
 * Prototype storage port for artifact bytes addressed by content reference.
 * The versioned domain identity of an artifact lives in the artifact model.
 */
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