package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.build.PackageGate;
import com.walpro.autobuilder.build.ProtectedPaths;
import com.walpro.autobuilder.run.build.BuildResult;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * T1-IE: when packaging fails only in files that must not be changed, the closure's repair item says where an allowed
 * fix lies, instead of naming the failure in the protected file (run 2026-11-23_03-29-34: 20 refusals in a row).
 */
class ClosureEvaluatorProtectedFailureTest {

    private static final Path OUTPUT = Path.of("/data/carry/output");
    private static final String FAILING = "/data/carry/output/src/test/java/x/DiagnosticScanServiceIT.java";

    private static ClosureEvaluator evaluator(PackageGate gate, ProtectedPaths paths) {
        return new ClosureEvaluator(new ClosureEvaluator.Checks(null, gate, null, null, null,
                new ClosureEvaluator.Criteria(null, null, null, null, paths, null, null)));
    }

    private static ClosureEvaluator.Attempt attempt() {
        return new ClosureEvaluator.Attempt("root", "spec", "c1", List::of, Map::of, () -> null, () -> OUTPUT,
                List::of, d -> null);
    }

    private static PackageGate failingIn(String file) {
        PackageGate gate = mock(PackageGate.class);
        when(gate.observePackageable(any())).thenReturn(new PackageGate.PackageObservation(BuildResult.COMPILE_ERROR,
                Optional.of("[ERROR] " + file + ":[3,36] cannot find symbol"), false, List.of(file)));
        return gate;
    }

    @Test
    void aFailureOnlyInProtectedFilesNamesTheAllowedFix() {
        ProtectedPaths paths = mock(ProtectedPaths.class);
        when(paths.isProtected("src/test/java/x/DiagnosticScanServiceIT.java")).thenReturn(true);

        var refusal = evaluator(failingIn(FAILING), paths).packaging(attempt()).orElseThrow();

        assertThat(refusal.repair().description())
                .contains("without changing a protected file")
                .contains("src/test/java/x/DiagnosticScanServiceIT.java, which must not be changed")
                .contains("answer #NoDiff and say so");
    }

    @Test
    void aFailureInAnAllowedFileKeepsTheOrdinaryItem() {
        ProtectedPaths paths = mock(ProtectedPaths.class);
        when(paths.isProtected(anyString())).thenReturn(false);

        var refusal = evaluator(failingIn("/data/carry/output/src/main/java/x/A.java"), paths).packaging(attempt())
                .orElseThrow();

        assertThat(refusal.repair().description())
                .startsWith("[BUILD_FIX] Make the application packageable and startable — packaging failed:")
                .doesNotContain("protected");
    }
}
