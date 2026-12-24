package com.walpro.autobuilder.build;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** What the bench says about a test that did not compile, and what one that only knows pass or not can say. */
class BuildBenchTest {

    @Test
    void aTestThatDoesNotCompileIsNamedWithTheCompilersOwnLine() {
        String out = """
                [INFO] Compiling 3 source files
                [ERROR] /tmp/t/src/test/java/org/x/RevClaimK7Test.java:[12,9] cannot find symbol
                [ERROR]   symbol:   class ElementType
                """;
        assertThat(BuildBench.compilerOn(out, "src/test/java/org/x/RevClaimK7Test.java"))
                .isEqualTo("RevClaimK7Test.java:[12,9] cannot find symbol");
        assertThat(BuildBench.compilerOn(out, "src/test/java/org/x/RevClaimK8Test.java"))
                .isEqualTo("RevClaimK8Test.java does not compile");
        assertThat(BuildBench.compilerOn(null, "a/B.java")).isEqualTo("B.java does not compile");
    }

    @Test
    void aBenchThatOnlyKnowsPassOrNotAnswersOutcomesFromIt() {
        TestBench yesNo = new TestBench() {
            public String compiles(java.nio.file.Path tree) { return null; }
            public java.util.Map<String, Boolean> run(java.nio.file.Path tree, java.util.Map<String, String> tests) {
                return java.util.Map.of("a", true, "b", false);
            }
        };
        var o = yesNo.outcomes(null, java.util.Map.of());
        assertThat(o.get("a")).isEqualTo(TestBench.Outcome.PASSED);
        assertThat(o.get("b")).isEqualTo(TestBench.Outcome.FAILED);
    }
}
