package com.walpro.autobuilder.kernel.domain.content;

import com.walpro.autobuilder.kernel.domain.DomainId;

public record ContentId(ContentDigest value)
        implements DomainId<ContentDigest> {}