package com.walpro.autobuilder.adapter;

import com.walpro.autobuilder.capability.api.Capability;
import com.walpro.autobuilder.port.ModelPort;
import com.walpro.autobuilder.protocol.LLMAgentProtocolInvoker;
import com.walpro.autobuilder.testsupport.SourceRoots;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** T4-ME: the catalogue in the journal, the inventory that says what belongs in it, and the contracts agree. */
class CapabilityCatalogueTest {

    private static final Path INVENTORY = Path.of("docs/architecture/capability-inventory.md");
    private static final Path CONTRACTS = Path.of("autobuilder-contracts/src/main/java/com/walpro/autobuilder/capability/api");

    private static final List<Capability<?, ?>> BUILT_INS =
            BuiltInCapabilitiesTest.all(mock(ModelPort.class), mock(LLMAgentProtocolInvoker.class));

    /** The contract an implementation answers: the capability interface it implements. */
    private static String contractOf(Capability<?, ?> capability) {
        return Arrays.stream(capability.getClass().getInterfaces()).filter(Capability.class::isAssignableFrom)
                .map(Class::getSimpleName).findFirst().orElseThrow();
    }

    @Test
    void theInventorysCatalogueIsWhatThisBuildInstalls() throws Exception {
        var row = Pattern.compile("\\| `([a-z-]+)` \\| `(\\w+Capability)` \\| `(\\w+)` \\|.*");
        var listed = Files.readAllLines(INVENTORY).stream().map(row::matcher).filter(java.util.regex.Matcher::matches)
                .map(m -> m.group(1) + " " + m.group(2) + " " + m.group(3)).toList();

        assertThat(listed).containsExactlyInAnyOrderElementsOf(BUILT_INS.stream().map(c ->
                c.descriptor().id().value().name() + " " + contractOf(c) + " " + c.getClass().getSimpleName()).toList());
        var installed = Arrays.stream(BuiltInCapabilities.class.getDeclaredConstructors())
                .filter(c -> c.isAnnotationPresent(Autowired.class)).findFirst().orElseThrow();
        assertThat(installed.getParameterCount()).as("the project, and each capability").isEqualTo(1 + BUILT_INS.size());
    }

    @Test
    void everyDescriptorSaysWhatItIsAndHowItIsVerified() {
        assertThat(BUILT_INS).allSatisfy(c -> {
            assertThat(c.descriptor().contracts()).as(c.getClass().getSimpleName()).isNotEmpty();
            assertThat(c.descriptor().provides()).as(c.getClass().getSimpleName()).isNotEmpty();
            assertThat(c.descriptor().verification()).as(c.getClass().getSimpleName()).isPresent();
        });
    }

    /** The contract alone carries a capability: a test puts another implementation in the built-in's place. */
    @Test
    void everyContractHasAStandInInATest() throws Exception {
        String tests = testSources();
        try (var files = Files.list(CONTRACTS)) {
            var contracts = files.map(f -> f.getFileName().toString().replace(".java", "")).filter(n -> n.endsWith("Capability")
                    && !n.equals("Capability")).sorted().toList();
            assertThat(contracts).hasSize(BUILT_INS.size());
            assertThat(contracts).allSatisfy(name -> assertThat(standIn(name).matcher(tests).find())
                    .as("a stand-in for " + name).isTrue());
        }
    }

    /** A mock of it, or a class of its own that implements it. */
    private static Pattern standIn(String contract) {
        String name = "(?:[\\w.]+\\.)?" + contract;
        return Pattern.compile("mock\\(\\s*" + name + "\\.class|@Mock\\s+(?:private\\s+)?" + name + "\\s|implements\\s+" + name
                + "\\s*\\{|new\\s+" + name + "\\s*\\(\\)\\s*\\{");
    }

    private static String testSources() {
        var all = new StringBuilder();
        for (Path main : SourceRoots.main()) {
            Path tests = main.resolveSibling(Path.of("java")).getParent().getParent().resolve("test/java");
            if (!Files.isDirectory(tests)) continue;
            try (Stream<Path> files = Files.walk(tests)) {
                for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) all.append(Files.readString(file));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return all.toString();
    }
}
