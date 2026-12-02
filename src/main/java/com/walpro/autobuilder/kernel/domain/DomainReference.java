package com.walpro.autobuilder.kernel.domain;

public interface DomainReference<
        I extends DomainId<?>,
        V extends DomainVersion<?>
        > {

    I id();

    V version();
}