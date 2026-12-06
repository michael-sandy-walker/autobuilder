package com.walpro.autobuilder.kernel.port;

import com.walpro.autobuilder.kernel.domain.content.*;

import java.io.InputStream;

/**
 * Storage port for payload bytes. Writes return a content reference and reads
 * use its content ID; the host's file adapter names each blob by its SHA-256.
 */
public interface ContentStore {

    ContentReference store(
            InputStream content,
            String mediaType
    );

    InputStream retrieve(ContentId id);

    boolean exists(ContentId id);
}