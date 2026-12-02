package com.walpro.autobuilder.kernel.domain;

public final class TypeReferences {

    private TypeReferences() {}

    public static void validate(
            String namespace,
            String name,
            int schemaVersion
    ) {

        if (namespace == null || namespace.isBlank()
                || name == null || name.isBlank()
                || schemaVersion < 1) {

            throw new IllegalArgumentException(
                    "Invalid semantic type"
            );
        }
    }
}