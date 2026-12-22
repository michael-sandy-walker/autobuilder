package com.walpro.autobuilder.kernel.domain.capability;

import com.walpro.autobuilder.kernel.domain.content.ContentDigest;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Hashes all descriptor fields with stable ordering for the set-valued fields. The verification procedure counts only
 * when one is named, so the digests journals already hold stay valid.
 */
public final class CapabilityDescriptorDigest {
    private CapabilityDescriptorDigest() {}

    public static ContentDigest of(CapabilityDescriptor descriptor) {
        String encoded = fields(descriptor.id().value().namespace(), descriptor.id().value().name(),
                descriptor.version().value(), descriptor.description(),
                sorted(descriptor.provides().stream().map(CapabilityDescriptorDigest::type)),
                sorted(descriptor.requires().stream().map(CapabilityDescriptorDigest::type)),
                sorted(descriptor.contracts().stream().map(value -> fields(contract(value.input()), contract(value.output())))),
                sorted(descriptor.permissions().stream().map(value -> fields(value.permission().namespace(),
                        value.permission().operation(), value.resourceType()))))
                + descriptor.verification().map(procedure -> fields(procedure.name())).orElse("");
        try {
            var bytes = MessageDigest.getInstance("SHA-256").digest(encoded.getBytes(StandardCharsets.UTF_8));
            return new ContentDigest("sha256", HexFormat.of().formatHex(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    private static String type(CapabilityType type) {
        return fields(type.namespace(), type.name(), Integer.toString(type.schemaVersion()));
    }

    private static String contract(ContractReference contract) {
        return fields(contract.id().value().toString(), contract.version().value());
    }

    private static String sorted(Stream<String> values) {
        return values.sorted().collect(Collectors.joining());
    }

    private static String fields(String... values) {
        return Stream.of(values).map(value -> value.length() + ":" + value).collect(Collectors.joining());
    }
}
