package com.walpro.autobuilder.controller;

import com.walpro.autobuilder.testsupport.SourceRoots;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** T4-ML: the ownership contracts in docs/architecture-reconciliation.md, section 3b, hold together. */
class OwnershipContractsTest {

    private static final Path MAP = Path.of("docs/architecture-reconciliation.md");

    @Test
    void noStateHasTwoOwners() throws IOException {
        Map<String, String> owner = new HashMap<>();
        contracts().forEach((service, owned) -> owned.forEach(state ->
                assertThat(owner.put(state, service)).as("%s is owned by %s and by", state, service).isNull()));
        assertThat(owner).isNotEmpty();
    }

    @Test
    void everyServiceAControllerUsesHasAContract() throws IOException {
        assertThat(contracts().keySet()).containsAll(ControllerSurfaceTest.SERVICES.values().stream()
                .flatMap(List::stream).map(Class::getSimpleName).toList());
    }

    @Test
    void everyContractStandsInItsClassComment() throws IOException {
        for (var service : contracts().keySet()) {
            var file = SourceRoots.mainJavaFiles().stream()
                    .filter(path -> path.endsWith(service + ".java")).findFirst().orElseThrow();
            var source = Files.readString(file);
            assertThat(source.replaceAll("\\s+\\*\\s+", " ")).as(service)
                    .contains("<p>Owns ").contains("Reads ").contains("Commands ");
        }
    }

    /** Per service the state it owns, as the table lists it. */
    private static Map<String, List<String>> contracts() throws IOException {
        Map<String, List<String>> contracts = new LinkedHashMap<>();
        var section = Files.readString(MAP).split("## 3b\\. ")[1].split("\n## ")[0];
        section.lines().filter(line -> line.startsWith("| `")).forEach(line -> {
            var cells = line.split("\\|");
            var owned = cells[2].strip();
            contracts.put(cells[1].strip().replace("`", ""),
                    owned.equals("nothing") ? List.of() : Arrays.stream(owned.split(";")).map(String::strip).toList());
        });
        return contracts;
    }
}
