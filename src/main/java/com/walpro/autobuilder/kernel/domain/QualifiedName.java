package com.walpro.autobuilder.kernel.domain;

public record QualifiedName(
        String namespace,
        String name
) {

    public QualifiedName {
        if (namespace == null || namespace.isBlank()
                || name == null || name.isBlank()) {

            throw new IllegalArgumentException(
                    "Invalid qualified name"
            );
        }
    }

    @Override
    public String toString() {
        return namespace + ":" + name;
    }
}