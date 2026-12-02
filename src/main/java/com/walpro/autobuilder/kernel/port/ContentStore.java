package com.walpro.autobuilder.kernel.port;

import com.walpro.autobuilder.kernel.domain.content.*;

import java.io.InputStream;

public interface ContentStore {

    ContentReference store(
            InputStream content,
            String mediaType
    );

    InputStream retrieve(ContentId id);

    boolean exists(ContentId id);
}