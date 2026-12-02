package com.walpro.autobuilder.kernel.port;

import com.walpro.autobuilder.kernel.domain.content.*;

import java.io.InputStream;

/**
 * Prototype storage port for payload bytes. Writes return a content reference
 * and reads use its content ID. The kernel model also declares an ArtifactStore
 * port with overlapping responsibilities.
 */
public interface ContentStore {

    ContentReference store(
            InputStream content,
            String mediaType
    );

    InputStream retrieve(ContentId id);

    boolean exists(ContentId id);
}