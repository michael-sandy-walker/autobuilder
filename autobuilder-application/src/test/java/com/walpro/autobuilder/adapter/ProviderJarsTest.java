package com.walpro.autobuilder.adapter;

import com.walpro.autobuilder.testsupport.ProviderJarFixture;
import com.walpro.autobuilder.util.HashingUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** T4-MO: providers arrive as jars, each loaded in a class loader that sees only the capability contract. */
class ProviderJarsTest {
    @TempDir
    Path folder;

    @Test
    @DisplayName("a jar's provider is loaded in its own class loader, with the jar's digest and source revision")
    void aJarsProviderIsLoadedInItsOwnClassLoader() throws Exception {
        Path jar = ProviderJarFixture.build(folder, "ledger.jar", "LedgerProvider", "fixture", "ledger-writer",
                "from the jar", "", "abc1234");
        var jars = new ProviderJars(folder);

        assertThat(jars.available()).containsExactly("ledger.jar");
        var loaded = jars.load("ledger.jar");

        assertThat(loaded).singleElement().satisfies(entry -> {
            assertThat(entry.provider().descriptor().reference().id().value().name()).isEqualTo("ledger-writer");
            assertThat(entry.provider().getClass().getClassLoader()).isNotSameAs(ProviderJars.class.getClassLoader());
            assertThat(entry.digest()).isEqualTo(HashingUtils.hashBytesSha256(Files.readAllBytes(jar)));
            assertThat(entry.sourceRevision()).contains("abc1234");
        });
        assertThat(jars.load("ledger.jar")).as("loaded once per jar content").isSameAs(loaded);
        assertThat(jars.of(loaded.getFirst().provider())).isPresent();
    }

    @Test
    @DisplayName("a provider that reaches into the host's own classes cannot be loaded")
    void aProviderReachingIntoTheHostIsNotLoaded() throws Exception {
        ProviderJarFixture.build(folder, "reach.jar", "ReachingProvider", "fixture", "reaching",
                "x", "System.out.println(com.walpro.autobuilder.platform.FileService.class);", null);

        assertThatThrownBy(() -> new ProviderJars(folder).load("reach.jar"))
                .hasMessageContaining("could not be loaded");
    }

    @Test
    @DisplayName("only jars in the folder are loaded")
    void onlyJarsInTheFolderAreLoaded() {
        var jars = new ProviderJars(folder.resolve("capabilities"));
        assertThatThrownBy(() -> jars.load("../elsewhere.jar")).hasMessageContaining("No jar named");
        assertThatThrownBy(() -> jars.load("missing.jar")).hasMessageContaining("No jar named");
    }
}
