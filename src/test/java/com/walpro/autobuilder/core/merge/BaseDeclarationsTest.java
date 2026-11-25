package com.walpro.autobuilder.core.merge;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T1-GX: the base side's declarations survive a merge that may add to them. The trees are shaped on the recorded ones
 * in {@code data/gradient-flower-field-2} (the 17:49 receiving build file, the brought copy held at the conflict, the
 * 17:52 candidate that was accepted): the receiving file names the project {@code app} and its start class; the
 * candidate carried the brought project's name and no start class.
 */
class BaseDeclarationsTest {

    private static String pom(String artifact, String mainClass, String... dependencies) {
        StringBuilder deps = new StringBuilder();
        for (String d : dependencies) {
            deps.append("    <dependency><groupId>org.example</groupId><artifactId>").append(d)
                    .append("</artifactId><version>1.0</version></dependency>\n");
        }
        return "<?xml version=\"1.0\"?>\n<project>\n  <modelVersion>4.0.0</modelVersion>\n  <groupId>com.example</groupId>\n"
                + "  <artifactId>" + artifact + "</artifactId>\n  <version>0.0.1-SNAPSHOT</version>\n"
                + "  <dependencies>\n" + deps + "  </dependencies>\n  <build><plugins><plugin><artifactId>jar-plugin</artifactId>"
                + (mainClass == null ? "" : "<configuration><archive><manifest><mainClass>" + mainClass
                + "</mainClass></manifest></archive></configuration>")
                + "</plugin></plugins></build>\n</project>\n";
    }

    private static final String RECEIVING = pom("app", "com.example.RainbowFrame", "gradient");
    private static final String BROUGHT = pom("screensaver", "com.example.screensaver.ScreensaverFrame", "flowers", "timer");

    @Test
    void theAcceptedCandidate_droppedTheReceivingProjectsNameAndStartClass() {
        String candidate = pom("screensaver", null, "gradient", "flowers", "timer");

        assertThat(BaseDeclarations.lost("app/pom.xml", RECEIVING, candidate))
                .anyMatch(l -> l.startsWith("/project/artifactId = app (now screensaver)"))
                .anyMatch(l -> l.contains("mainClass = com.example.RainbowFrame (removed)"));
    }

    @Test
    void aMergeThatAddsTheBroughtDependencies_losesNothing() {
        assertThat(BaseDeclarations.lost("app/pom.xml", RECEIVING, pom("app", "com.example.RainbowFrame",
                "gradient", "flowers", "timer"))).isEmpty();
    }

    @Test
    void knownNegative_theBroughtSideAsBase_keepsTheBroughtSidesDeclarations() {
        String ontoBrought = pom("screensaver", "com.example.screensaver.ScreensaverFrame", "flowers", "timer", "gradient");

        assertThat(BaseDeclarations.lost("app/pom.xml", BROUGHT, ontoBrought)).isEmpty();
        assertThat(BaseDeclarations.lost("app/pom.xml", RECEIVING, ontoBrought)).as("the same file judged against the other base")
                .isNotEmpty();
    }

    @Test
    void codeKeepsTheBasesMembers_andMayAddItsOwn() {
        String base = "package k;\nclass Knot {\n  int twist() { return 1; }\n  void tie() { }\n}\n";

        assertThat(BaseDeclarations.lost("src/main/java/k/Knot.java", base,
                "package k;\nclass Knot {\n  int twist() { return 1; }\n  void tie() { }\n  void loosen() { }\n}\n")).isEmpty();
        assertThat(BaseDeclarations.lost("src/main/java/k/Knot.java", base,
                "package k;\nclass Knot {\n  int twist() { return 2; }\n  void loosen() { }\n}\n")).isNotEmpty();
    }

    @Test
    void noOpinion_onOtherFiles_onUnreadableCandidates_andOnNoChange() {
        assertThat(BaseDeclarations.lost("README.md", "# a\n", "# b\n")).isEmpty();
        assertThat(BaseDeclarations.lost("app/pom.xml", RECEIVING, "<project><artifactId>")).isEmpty();
        assertThat(BaseDeclarations.lost("app/pom.xml", RECEIVING, RECEIVING)).isEmpty();
    }
}
