package com.walpro.autobuilder.core.build;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.agent.evolution.model.EvolutionOutcome;
import com.walpro.autobuilder.agent.evolution.model.FileMutation;
import com.walpro.autobuilder.core.build.inject.CompileFixInjector;
import com.walpro.autobuilder.core.build.inject.ExpressionTypeWitnessResolver;
import com.walpro.autobuilder.core.build.inject.FixAttemptLedger;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.merge.MergeRollbackService;
import com.walpro.autobuilder.core.service.FileService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * T2-FF, the loop's own path on a run's own data, off unless asked ({@code -Dt2ff.base=<dir whose output/ holds the
 * run's final tree> -Dt2ff.answer=<the run's evolution answer>}): the answer's files go through the production compile
 * probe -- a real Maven build, the static classifier, the injector chain with the witness resolver, the re-probe --
 * exactly as a candidate does in a run. Field case: run 2026-11-22_16-06-49's 16:34 candidate, rejected in the run on
 * the inference conflict.
 */
@EnabledIfSystemProperty(named = "t2ff.base", matches = ".+")
class ExpressionTypeWitnessProbeLiveTest {

    @Test
    void theRunsRejectedCandidatePassesTheProbeWithTheRepair() throws Exception {
        Path base = Path.of(System.getProperty("t2ff.base"));
        String answer = Files.readString(Path.of(System.getProperty("t2ff.answer")));
        List<FileMutation> files = new ArrayList<>();
        Matcher m = Pattern.compile("```[a-zA-Z]*\\s*\\[([^\\]]+)\\]\\n(.*?)```", Pattern.DOTALL).matcher(answer);
        while (m.find()) files.add(new FileMutation(m.group(1).strip(), m.group(2)));

        FileService fileService = new FileService(base.toString(), new ObjectMapper());
        BuildExecutor maven = new BuildExecutor(true, "mvn -q -o compile", 600_000L, base.resolve("output").toString());
        FixAttemptLedger ledger = new FixAttemptLedger(fileService);
        BuildErrorClassifierAgent staticAgent = mock(BuildErrorClassifierAgent.class);
        when(staticAgent.classify(org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(inv -> BuildErrorClassifier.classify(inv.getArgument(0)));
        CompileFixInjector injector = new CompileFixInjector(List.of(new ExpressionTypeWitnessResolver()), ledger,
                staticAgent, mock(com.walpro.autobuilder.core.build.inject.SymbolImportLookupService.class),
                mock(com.walpro.autobuilder.core.build.inject.WellKnownPackageRegistry.class));
        CompileProbeService probe = new CompileProbeService(fileService, new MergeRollbackService(), maven, injector,
                new PackageFragmentationCheck(fileService),
                new com.walpro.autobuilder.core.build.inject.TestDependencyEnsurer(fileService));
        ReflectionTestUtils.setField(probe, "fileBasePath", base.toString());
        CycleContextData context = CycleContextData.builder().cycleName("cycle-replay").outputPath(fileService.resolveSecurePath("output").toString())
                .evolutionRanThisCycle(true).evolutionOutcome(new EvolutionOutcome(files, List.of(), "llm", "")).build();

        CompileProbeService.ProbeResult result = probe.probe(context, true);

        System.out.println("T2-FF probe: " + result.outcome().result() + " fixes=" + result.appliedFixes());
        assertThat(result.appliedFixes()).extracting(f -> f.record().rule()).contains("expression-type-witness");
        assertThat(result.outcome().result()).isEqualTo(BuildResult.COMPILE_OK);
    }
}
