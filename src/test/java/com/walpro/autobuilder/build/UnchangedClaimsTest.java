package com.walpro.autobuilder.build;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.platform.FileService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

import com.walpro.autobuilder.structure.AdoptionManifest;
import com.walpro.autobuilder.structure.DerivedTestsFile;
/**
 * T4-DK: a claim that nothing was changed, answered by the changes since adoption. The wordings are the
 * loop's own, from receiver-questions runs 2026-09-26_21-50-02 and _22-44-36.
 */
class UnchangedClaimsTest {

    private static final String GOAL = "The one class to change is StuckQuestions. It already works as its class comment says.";
    private static final AdoptionManifest.Changes ONLY_THE_ONE = new AdoptionManifest.Changes(
            List.of("src/main/java/com/walpro/autobuilder/core/build/StuckQuestions.java"), List.of(), List.of());

    @TempDir
    Path root;

    @Test
    void theLoopsOwnWordingIsProvenWhenOnlyTheNamedClassChanged() {
        for (String c : List.of(
                "No files under `src/test/java` have been modified",
                "All other classes under `src/main/java` remain unchanged",
                "The project's packages, classes, and naming are preserved",
                "Only StuckQuestions.java under src/main/java is modified; no file under src/test is changed")) {
            assertThat(UnchangedClaims.provenBy(c, ONLY_THE_ONE, GOAL)).as(c).isTrue();
        }
    }

    @Test
    void aChangeTheClaimDeniesIsNotProven() {
        AdoptionManifest.Changes testTouched = new AdoptionManifest.Changes(
                List.of("src/main/java/com/walpro/autobuilder/core/build/StuckQuestions.java",
                        "src/test/java/com/walpro/autobuilder/core/build/StuckQuestionsSpecTest.java"), List.of(), List.of());
        assertThat(UnchangedClaims.provenBy("No files under `src/test/java` have been modified", testTouched, GOAL)).isFalse();

        AdoptionManifest.Changes otherChanged = new AdoptionManifest.Changes(
                List.of("src/main/java/com/walpro/autobuilder/core/build/DeclaredMembers.java"), List.of(), List.of());
        assertThat(UnchangedClaims.provenBy("All other classes under `src/main/java` remain unchanged", otherChanged, GOAL)).isFalse();
        assertThat(UnchangedClaims.provenBy("Only StuckQuestions.java under src/main/java is modified", otherChanged, GOAL)).isFalse();

        AdoptionManifest.Changes removed = new AdoptionManifest.Changes(List.of(), List.of(),
                List.of("src/main/java/com/walpro/autobuilder/core/build/DeclaredMembers.java"));
        assertThat(UnchangedClaims.provenBy("The project's packages, classes, and naming are preserved", removed, GOAL)).isFalse();
    }

    @Test
    void aClaimWithAnythingElseInItIsLeftToTheReader() {
        assertThat(UnchangedClaims.provenBy("No files under src/test/java have been modified and every coil is aligned",
                ONLY_THE_ONE, GOAL)).isFalse();
        assertThat(UnchangedClaims.provenBy("StuckQuestions answers JDK receivers", ONLY_THE_ONE, GOAL)).isFalse();
        assertThat(UnchangedClaims.provenBy("No files under src/test/java have been modified", null, GOAL)).isFalse();
    }

    @Test
    void theManifestRecordsTheAdoptedTreeOnceAndReportsWhatChangedSince() throws Exception {
        Path out = root.resolve("output");
        Files.createDirectories(out.resolve("src/main/java/org/ink"));
        Files.createDirectories(out.resolve("target"));
        Files.writeString(out.resolve("src/main/java/org/ink/Quill.java"), "class Quill {}");
        Files.writeString(out.resolve("src/main/java/org/ink/Well.java"), "class Well {}");
        Files.writeString(out.resolve("target/Quill.class"), "bytes");
        Files.createDirectories(root.resolve("meta"));
        AdoptionManifest manifest = new AdoptionManifest(new FileService(root.toString(), new ObjectMapper()));

        manifest.recordIfAbsent();
        Files.writeString(out.resolve("src/main/java/org/ink/Quill.java"), "class Quill { int nib; }");
        Files.writeString(out.resolve("src/main/java/org/ink/Nib.java"), "class Nib {}");
        Files.delete(out.resolve("src/main/java/org/ink/Well.java"));
        Files.writeString(out.resolve("target/Quill.class"), "other bytes");
        manifest.recordIfAbsent(); // a second call keeps the adoption's manifest

        AdoptionManifest.Changes c = manifest.changes().orElseThrow();
        assertThat(c.modified()).containsExactly("src/main/java/org/ink/Quill.java");
        assertThat(c.added()).containsExactly("src/main/java/org/ink/Nib.java");
        assertThat(c.removed()).containsExactly("src/main/java/org/ink/Well.java");
    }

    /** Shape only: every part a no-change claim, whatever the changes say. */
    @org.junit.jupiter.api.Test
    void aClaimThatNothingChangedIsRecognisedWithoutAnyChanges() {
        org.assertj.core.api.Assertions.assertThat(UnchangedClaims.isClaim("All other classes under src/main remain unchanged")).isTrue();
        org.assertj.core.api.Assertions.assertThat(UnchangedClaims.isClaim("No files under src/test are modified; only Quill.java is modified")).isTrue();
        org.assertj.core.api.Assertions.assertThat(UnchangedClaims.isClaim("No files under src/test are modified; Quill dries in three seconds")).isFalse();
        org.assertj.core.api.Assertions.assertThat(UnchangedClaims.isClaim("")).isFalse();
    }
    /**
     * The templates the planner is given are the shapes this class proves -- filled in, each is a claim and
     * is proven when only the named class changed; and one that a change contradicts is not.
     */
    @Test
    void everyTemplateTheCriteriaAreWrittenInIsRecognisedAndProven() {
        for (String template : UnchangedClaims.TEMPLATES) {
            String claim = template.replace("<path>", "src/test").replace("<Class>", "StuckQuestions");
            if (template.startsWith("All other") || template.startsWith("Only")) {
                claim = template.replace("<path>", "src/main/java").replace("<Class>", "StuckQuestions");
            }
            assertThat(UnchangedClaims.isClaim(claim)).as(claim).isTrue();
            assertThat(UnchangedClaims.provenBy(claim, ONLY_THE_ONE, GOAL)).as(claim).isTrue();
        }
        AdoptionManifest.Changes testTouched = new AdoptionManifest.Changes(
                List.of("src/test/java/com/walpro/autobuilder/core/build/StuckQuestionsTest.java"), List.of(), List.of());
        assertThat(UnchangedClaims.provenBy("No file under src/test is changed", testTouched, GOAL)).isFalse();
    }

    @Test
    void thePlannerIsGivenTheTemplates() {
        String prompt = com.walpro.autobuilder.protocol.planner.PlannerProtocolContract.getSystemPrompt();
        for (String template : UnchangedClaims.TEMPLATES) assertThat(prompt).contains("'" + template + "'");
    }

    /** The user's decision 2026-10-02, record first: the changes answer such a claim either way. */
    @Test
    void theChangesAnswerEitherWay_andOnlyANoChangeClaim() {
        AdoptionManifest.Changes testTouched = new AdoptionManifest.Changes(
                List.of("src/test/java/com/walpro/autobuilder/core/build/StuckQuestionsSpecTest.java"), List.of(), List.of());
        assertThat(UnchangedClaims.answer("No file under src/test is changed", ONLY_THE_ONE, GOAL)).isTrue();
        assertThat(UnchangedClaims.answer("No file under src/test is changed", testTouched, GOAL)).isFalse();
        assertThat(UnchangedClaims.answer("StuckQuestions answers a package question", testTouched, GOAL)).isNull();
        assertThat(UnchangedClaims.answer("No file under src/test is changed", null, GOAL)).isNull();
    }

    /**
     * T6-U, field109 edit-hunks run 1: 11/11, refused closure to the end on "No file under src/test/java is changed" --
     * the 98 files added there were all tests the framework wrote from the requirements, none the loop's.
     */
    @Test
    void theTestsWrittenFromTheRequirementsAreNoneOfTheLoopsChanges() throws Exception {
        Path out = root.resolve("output");
        Files.createDirectories(out.resolve("src/test/java/org/ink"));
        Files.writeString(out.resolve("src/test/java/org/ink/QuillTest.java"), "class QuillTest {}");
        Files.createDirectories(root.resolve("meta"));
        FileService files = new FileService(root.toString(), new ObjectMapper());
        AdoptionManifest manifest = new AdoptionManifest(files);
        manifest.recordIfAbsent();
        String derived = "src/test/java/org/ink/DerivedClaim001Test.java";
        Files.writeString(out.resolve(derived), "class DerivedClaim001Test {}");
        files.writeFile(DerivedTestsFile.PATH, "[{\"requirement\":\"r\",\"claim\":\"c\",\"path\":\"" + derived
                + "\",\"content\":\"class DerivedClaim001Test {}\",\"status\":\"ACCEPTED\",\"reason\":\"ok\"}]");
        String claim = "No file under src/test/java is changed";

        assertThat(UnchangedClaims.isClaim(claim)).as("the field109 criterion is one of these claims").isTrue();
        assertThat(manifest.changes().orElseThrow().added()).isEmpty();
        assertThat(UnchangedClaims.answer(claim, manifest.changes().orElseThrow(), "")).isTrue();

        Files.writeString(out.resolve("src/test/java/org/ink/LoopsOwnTest.java"), "class LoopsOwnTest {}");
        assertThat(manifest.changes().orElseThrow().added()).containsExactly("src/test/java/org/ink/LoopsOwnTest.java");
        assertThat(UnchangedClaims.answer(claim, manifest.changes().orElseThrow(), "")).isFalse();
    }

    /**
     * T6-U, field110 edit-hunks run 3 (11/11, refused to the deadline): the seed says "do not modify the existing
     * tests; add new tests beside them", the operator protected exactly the existing test, the planner wrote "No file
     * under src/test/java is changed", and the loop added a test of its own. The operator sets the boundary.
     */
    @Test
    void aNoChangeClaimOverAPathTheOperatorSpokeAboutCountsOnlyWhatTheOperatorProtects() {
        String existing = "src/test/java/org/ink/QuillTest.java";
        UnchangedClaims.Boundary operator = new UnchangedClaims.Boundary() {
            public boolean declaresUnder(String scope) { return existing.startsWith(scope.replaceAll("/$", "") + "/"); }
            public boolean protects(String path) { return path.equals(existing); }
        };
        String claim = "No file under `src/test/java` is changed";
        var added = new AdoptionManifest.Changes(List.of(), List.of("src/test/java/org/ink/LoopsOwnTest.java"), List.of());
        var modified = new AdoptionManifest.Changes(List.of(existing), List.of(), List.of());

        assertThat(UnchangedClaims.answer(claim, added, "", operator)).as("an added test is the seed's to allow").isTrue();
        assertThat(UnchangedClaims.answer(claim, modified, "", operator)).as("a protected test modified").isFalse();
        assertThat(UnchangedClaims.answer(claim, added, "")).as("no boundary: the claim's letter, as before").isFalse();
        UnchangedClaims.Boundary silent = new UnchangedClaims.Boundary() {
            public boolean declaresUnder(String scope) { return false; }
            public boolean protects(String path) { return false; }
        };
        assertThat(UnchangedClaims.answer(claim, added, "", silent))
                .as("a path the operator said nothing about keeps the claim's letter").isFalse();
    }

    /** The form the seed's rule needed: what the tree had is untouched; what was added is allowed. */
    @Test
    void noExistingFileChangedAllowsAddedFilesAndRefusesModifiedOrRemovedOnes() {
        String claim = "No existing file under src/test/java is changed";
        assertThat(UnchangedClaims.TEMPLATES).contains("No existing file under <path> is changed");
        assertThat(UnchangedClaims.isClaim(claim)).isTrue();
        assertThat(UnchangedClaims.answer(claim, new AdoptionManifest.Changes(List.of(),
                List.of("src/test/java/org/ink/NewTest.java"), List.of()), "")).isTrue();
        assertThat(UnchangedClaims.answer(claim, new AdoptionManifest.Changes(List.of("src/test/java/org/ink/QuillTest.java"),
                List.of(), List.of()), "")).isFalse();
        assertThat(UnchangedClaims.answer(claim, new AdoptionManifest.Changes(List.of(), List.of(),
                List.of("src/test/java/org/ink/QuillTest.java")), "")).isFalse();
        assertThat(UnchangedClaims.answer(claim, new AdoptionManifest.Changes(List.of("src/main/java/org/ink/Quill.java"),
                List.of(), List.of()), "")).as("outside the path").isTrue();
    }
}
