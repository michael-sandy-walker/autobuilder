package com.walpro.autobuilder.kernel.persistence;

import com.walpro.autobuilder.kernel.domain.content.ContentReference;

import java.io.InputStream;

/**
 * Project storage port for artifact and evidence bytes. Writes return a
 * content reference that callers use for lookup. Artifact identity and
 * version belong to the artifact model.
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
