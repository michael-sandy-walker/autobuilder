package com.walpro.autobuilder.kernel.domain;

public interface TypeReference {

    String namespace();

    String name();

    int schemaVersion();

    default String qualifiedName() {
        return namespace() + ":" + name()
                + "/v" + schemaVersion();
    }

    static void validate(
            String namespace,
            String name,
            int schemaVersion
    ) {
        if (namespace == null || namespace.isBlank()) {
            throw new IllegalArgumentException(
                    "Namespace must not be blank"
            );
        }

        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException(
                    "Name must not be blank"
            );
        }

        if (schemaVersion < 1) {
            throw new IllegalArgumentException(
                    "Schema version must be positive"
            );
        }
    }
}