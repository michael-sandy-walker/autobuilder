package com.walpro.autobuilder.run.build;

public enum BuildErrorKind {
    MISSING_POM,
    DEPENDENCY_NOT_RESOLVABLE,
    CANNOT_FIND_SYMBOL,
    PACKAGE_DOES_NOT_EXIST,
    /**
     * T2-FF: a generic call's type parameter is fixed by one part of a statement and contradicted by another
     * ("inference variable T has incompatible bounds"). Before 2026-11-22 it fell to UNKNOWN, so no deterministic
     * fix could ever run on it -- half of all probe failures over 111 runs carried it.
     */
    INFERENCE_CONFLICT,
    UNKNOWN
}
