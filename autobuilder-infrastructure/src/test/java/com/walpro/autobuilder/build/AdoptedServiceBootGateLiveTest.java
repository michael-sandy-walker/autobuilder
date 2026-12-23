package com.walpro.autobuilder.build;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.structure.EndpointSurfaceQuery;
import com.walpro.autobuilder.platform.FileService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

import com.walpro.autobuilder.structure.AdoptionManifest;
/**
 * T4-FF, the boot gate on a run's own final tree, off unless asked ({@code -Dt4ff.base=<dir holding output/ with the
 * packaged artifact and meta/ with the adoption record>} {@code -Dt4ff.spec=<the root goal's specification>}). Field
 * case: firestarter-controllers run 2026-11-22_18-41-50, adopted serving nothing, its controllers merged during the
 * run; the gate demanded no surface, accepted a process that started and exited, and the run ended GOAL_FULFILLED with
 * every endpoint check failing. With the rule reading the code as it is now, the gate demands the specification's
 * endpoints and refuses.
 */
@EnabledIfSystemProperty(named = "t4ff.base", matches = ".+")
class AdoptedServiceBootGateLiveTest {

    @Test
    void theRunsFinalTreeIsRefusedByTheBootGate() throws Exception {
        Path base = Path.of(System.getProperty("t4ff.base"));
        String spec = Files.readString(Path.of(System.getProperty("t4ff.spec")));
        FileService fileService = new FileService(base.toString(), new ObjectMapper());
        AdoptionManifest manifest = new AdoptionManifest(fileService);
        assertThat(manifest.servedAtAdoption()).as("the record of the run: served nothing at adoption").contains(false);

        EndpointSurfaceQuery query = new EndpointSurfaceQuery();
        query.setAdoptionManifest(manifest);
        System.out.println("T4-FF declared: " + query.declaredInSpec(spec));
        assertThat(query.declaredInSpec(spec)).isNotEmpty();

        BuildExecutor maven = new BuildExecutor(true, "mvn -q -o package", 600_000L, base.resolve("output").toString());
        LaunchingBootGate gate = new LaunchingBootGate(true, "java -jar {artifact}", "", 60_000L, 5_000L, maven, query);
        ReflectionTestUtils.setField(gate, "fileBasePath", base.toString());

        Optional<String> refused = gate.verifyBootsAndServes("cycle-replay", spec, List.of());

        System.out.println("T4-FF boot gate: " + refused.orElse("<no refusal>"));
        assertThat(refused).isPresent();
    }
}
