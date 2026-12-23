package com.walpro.autobuilder.build;

import com.walpro.autobuilder.testsupport.BootLooks;
import com.walpro.autobuilder.structure.CommandSurfaceQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import com.walpro.autobuilder.run.goal.ClaimRefutation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T4-CU: the verifier's contract is that it refutes and never confirms, and that everything
 * expensive sits behind a decision made in memory. Both are asserted against the collaborators,
 * since "did not package the artifact" is the actual claim for two thirds of closures.
 */
@ExtendWith(MockitoExtension.class)
class BehaviouralClosureVerifierTest {

    @Mock private PackageGate packageGate;
    @Mock private BootGate bootGate;

    private BehaviouralClosureVerifier verifier;

    /** Verbatim from run 2026-07-30_21-25-43's goal tree — the closure that was false. */
    private static final String EXECUTABLE =
            "POST /books with title longer than 120 characters returns HTTP 400";

    /** The shape two thirds of criteria have: a claim about structure, not about behaviour. */
    private static final String STRUCTURAL =
            "The Book model declares validation annotations for title and isbn";

    @BeforeEach
    void setUp() {
        verifier = new BehaviouralClosureVerifier(packageGate, bootGate,
                new ExercisableCriterionQuery(new CommandSurfaceQuery(), "java -jar {artifact}"));
        lenient().when(packageGate.observePackageable(org.mockito.ArgumentMatchers.any())).thenReturn(packages(Optional.empty()));
    }

    @Test
    void theModelFallbackIsOnByDefaultAndReachesTheGate() {
        // T4-CU residual (1): this edge is the ONE caller BootGate reserves the fallback for, and
        // it passed false from the day it shipped. The assertion is on the argument, because
        // "designed on, wired off" is exactly how that went unnoticed for seven weeks.
        when(bootGate.observeForClosure(org.mockito.ArgumentMatchers.any(), isNull(), any(), anyBoolean()))
                .thenReturn(BootLooks.saw(Optional.empty()));

        verifier.refute("goal-1", List.of(EXECUTABLE), null);

        verify(bootGate).observeForClosure(org.mockito.ArgumentMatchers.any(), isNull(), any(), eq(true));
    }

    @Test
    void theModelFallbackCanBeTurnedOffWithoutARebuild() {
        // The off-switch has to be real: the cap is 5 fallbacks per sweep and the breaker opens on
        // 5 consecutive failures, so one sweep against an unhealthy model is enough to open it.
        verifier.setModelFallbackAtClosure(false);
        when(bootGate.observeForClosure(org.mockito.ArgumentMatchers.any(), isNull(), any(), anyBoolean()))
                .thenReturn(BootLooks.saw(Optional.empty()));

        verifier.refute("goal-1", List.of(EXECUTABLE), null);

        verify(bootGate).observeForClosure(org.mockito.ArgumentMatchers.any(), isNull(), any(), eq(false));
    }

    @Test
    void aCriterionTheArtifactRefutesBlocksTheClaim() {
        when(bootGate.observeForClosure(org.mockito.ArgumentMatchers.any(), isNull(), any(), anyBoolean()))
                .thenReturn(BootLooks.saw(Optional.of(new ClaimRefutation(
                        "POST /books -> 400, but the running application answered 201",
                        List.of(EXECUTABLE)))));

        assertThat(verifier.refute("goal-1", List.of(EXECUTABLE), null))
                .hasValueSatisfying(r -> {
                    assertThat(r.description()).contains("answered 201");
                    // T4-CU: the criterion travels with the verdict. Asserted here because the
                    // whole point of the widening is that this survives the return.
                    assertThat(r.refutedCriteria()).containsExactly(EXECUTABLE);
                });
    }

    @Test
    void aCriterionTheArtifactUpholdsIsNotRefuted() {
        when(bootGate.observeForClosure(org.mockito.ArgumentMatchers.any(), isNull(), any(), anyBoolean()))
                .thenReturn(BootLooks.saw(Optional.empty()));

        assertThat(verifier.refute("goal-1", List.of(EXECUTABLE), null)).isEmpty();
    }

    /**
     * T1-FW. The filter asked {@code parse(...).isPresent()}, which succeeds for a requirement
     * naming an input PATTERN -- and the synthesizer then abstains on every one of them. So a
     * claim carrying only criteria of that shape cleared the in-memory decision this class exists
     * to make, bought a package build and a boot, and probed nothing. RED before the filter moved
     * to {@code exercisable}: {@code verifyPackageable} was called.
     */
    @Test
    void aClaimWhoseCriteriaNothingCanGroundBuysNoPackageAndNoBoot() {
        String ungroundable = "GET /loans?memberId={id} returns HTTP 200 with the member's loans";

        assertThat(verifier.refute("goal-1", List.of(ungroundable), null)).isEmpty();

        verify(packageGate, never()).observePackageable(org.mockito.ArgumentMatchers.any());
        verify(bootGate, never()).observeForClosure(org.mockito.ArgumentMatchers.any(), anyString(), any(), anyBoolean());
    }

    @Test
    void criteriaThatCannotBeExecutedCostNothingAtAll() {
        // The common case — 302 of 452 closed subgoals across 32 corpora have only criteria like
        // this. If they reached the gates, the check would cost a package build and a boot on every
        // closure instead of a third of them.
        assertThat(verifier.refute("goal-1", List.of(STRUCTURAL), null)).isEmpty();

        verify(packageGate, never()).observePackageable(org.mockito.ArgumentMatchers.any());
        verify(bootGate, never()).observeForClosure(org.mockito.ArgumentMatchers.any(), anyString(), any(), anyBoolean());
    }

    @Test
    void onlyTheExecutableSubsetIsSentToTheGate() {
        // A work item usually mixes both kinds. Passing the structural ones through would ask the
        // gate to execute something it cannot, and its abstention would read as a pass.
        when(bootGate.observeForClosure(org.mockito.ArgumentMatchers.any(), isNull(), any(), anyBoolean()))
                .thenReturn(BootLooks.saw(Optional.empty()));

        verifier.refute("goal-1", List.of(STRUCTURAL, EXECUTABLE, STRUCTURAL), null);

        verify(bootGate).observeForClosure(org.mockito.ArgumentMatchers.any(), isNull(), eq(List.of(EXECUTABLE)), anyBoolean());
    }

    /** T1-IF, run 2026-12-23_19-28-08: the Books goal, held open four times for the loans endpoint nobody had built yet. */
    @Test
    void aFailureOfAnEndpointNoneOfItsCriteriaNamesDoesNotHoldAGoalOpen_oneItNamesDoes() {
        var refuted = ClaimRefutation.unattributed("the application runs, but spec-named endpoint(s) fail at runtime: GET /loans");
        when(bootGate.observeForClosure(org.mockito.ArgumentMatchers.any(), isNull(), any(), anyBoolean()))
                .thenReturn(new BootGate.BootObservation(false, List.of(EXECUTABLE), List.of(), 0L, Optional.of(refuted),
                        List.of("GET /loans")));

        assertThat(verifier.refute("books", List.of(EXECUTABLE, "GET /books returns HTTP 200"), null)).isEmpty();
        assertThat(verifier.refute("loans", List.of(EXECUTABLE, "GET /loans?memberId={id} returns the member's loans"), null))
                .as("its own endpoint, though no criterion of it could be asked").contains(refuted);

        // An application that does not run, or a criterion refuted beside the endpoint, is no failure apart.
        when(bootGate.observeForClosure(org.mockito.ArgumentMatchers.any(), isNull(), any(), anyBoolean()))
                .thenReturn(BootLooks.saw(Optional.of(refuted)));
        assertThat(verifier.refute("books", List.of(EXECUTABLE), null)).contains(refuted);
    }

    @Test
    void anArtifactThatWillNotPackageIsNotEvidenceOfAFalseClaim() {
        // That is the build machinery's problem and it has its own gates. Refuting here would block
        // a closure on an unrelated defect.
        when(packageGate.observePackageable(org.mockito.ArgumentMatchers.any())).thenReturn(packages(Optional.of("package failed")));

        assertThat(verifier.refute("goal-1", List.of(EXECUTABLE), null)).isEmpty();
        verify(bootGate, never()).observeForClosure(org.mockito.ArgumentMatchers.any(), anyString(), any(), anyBoolean());
    }

    @Test
    void theWorkItemsOwnClaimsAreCheckedRatherThanTheWholeSpecification() {
        // An empty specification text is deliberate: the closure edge already asks whether the
        // artifact satisfies the spec. Folding the spec in here would decide one work item's fate
        // on requirements it never claimed.
        when(bootGate.observeForClosure(org.mockito.ArgumentMatchers.any(), isNull(), any(), anyBoolean()))
                .thenReturn(BootLooks.saw(Optional.empty()));

        verifier.refute("goal-1", List.of(EXECUTABLE), null);

        verify(bootGate).observeForClosure(org.mockito.ArgumentMatchers.any(), isNull(), any(), anyBoolean());
    }

    @Test
    void noCriteriaMeansNoOpinion() {
        assertThat(verifier.refute("goal-1", List.of(), null)).isEmpty();
        assertThat(verifier.refute("goal-1", null, null)).isEmpty();
    }

    // --- T2-ET: an item raised from an observation is answered by re-taking the observation ---

    /** Invented wording; the gate's summaries are deterministic, which is what identity relies on. */
    private static final String DEFECT = "the widget exits at startup (exit 1) - no launcher declared in widget.jar";

    @Test
    void theSameDefectObservedAgainRefutesTheClosure() {
        when(bootGate.observeForClosure(org.mockito.ArgumentMatchers.any(), isNull(), eq(List.of()), eq(false)))
                .thenReturn(observation(false, Optional.of(ClaimRefutation.unattributed(DEFECT))));

        var recheck = verifier.recheckObservedDefect("goal-1", DEFECT, null);
        assertThat(recheck.reproduced()).isPresent();
        assertThat(recheck.servedCleanly()).isFalse();
    }

    @Test
    void aDifferentDefectMeansThisItemsRepairLanded() {
        // 13 of the 37 classified archive closures looked like this: the item's defect was gone and
        // the launch failed on the NEXT one. Refusing would keep a stale description as the work.
        when(bootGate.observeForClosure(org.mockito.ArgumentMatchers.any(), isNull(), eq(List.of()), eq(false)))
                .thenReturn(observation(false, Optional.of(ClaimRefutation.unattributed(
                        "the widget exits at startup (exit 1) - collaborator Frobnicator could not be found"))));

        var recheck = verifier.recheckObservedDefect("goal-1", DEFECT, null);
        assertThat(recheck.reproduced()).isEmpty();
        assertThat(recheck.servedCleanly()).as("a different defect is not a clean run").isFalse();
    }

    /** T1-HN: the positive half -- seen to serve cleanly is evidence the journal can close the item on. */
    @Test
    void aCleanServingLaunchIsReportedAsSuch() {
        when(bootGate.observeForClosure(org.mockito.ArgumentMatchers.any(), isNull(), eq(List.of()), eq(false)))
                .thenReturn(observation(true, Optional.empty()));

        var recheck = verifier.recheckObservedDefect("goal-1", DEFECT, null);
        assertThat(recheck.reproduced()).isEmpty();
        assertThat(recheck.servedCleanly()).isTrue();
    }

    /** T1-HN: an abstained launch shows nothing either way. */
    @Test
    void anAbstainedLaunchIsNotACleanRun() {
        when(bootGate.observeForClosure(org.mockito.ArgumentMatchers.any(), isNull(), eq(List.of()), eq(false)))
                .thenReturn(BootGate.BootObservation.abstained());

        var recheck = verifier.recheckObservedDefect("goal-1", DEFECT, null);
        assertThat(recheck.reproduced()).isEmpty();
        assertThat(recheck.servedCleanly()).isFalse();
    }

    @Test
    void anUnpackageableTreeIsNoOpinionAndNeverLaunches() {
        when(packageGate.observePackageable(org.mockito.ArgumentMatchers.any())).thenReturn(packages(Optional.of("does not package")));

        assertThat(verifier.recheckObservedDefect("goal-1", DEFECT, null)).isEqualTo(
                com.walpro.autobuilder.build.ClosureClaimVerifier.DefectRecheck.unobserved());
        verify(bootGate, never()).observeForClosure(org.mockito.ArgumentMatchers.any(), any(), any(), anyBoolean());
    }

    /** T4-MG: a clean look is evidence for the published inputs it was made on, and for none if they changed during it. */
    @Test
    void aCleanLookCarriesThePublishedInputsItWasMadeOn(@org.junit.jupiter.api.io.TempDir java.nio.file.Path project)
            throws Exception {
        var files = new com.walpro.autobuilder.platform.FileService(project.toString(),
                new com.fasterxml.jackson.databind.ObjectMapper());
        files.writeFile("output/src/main/java/App.java", "class App {}");
        var roles = new FileRoleClassifier(new BuildToolProbeProperties());
        verifier.setFiles(files);
        verifier.setRoles(roles);
        var published = CompileProbeWorkspace.inputDigests(files.resolveSecurePath("output"), roles);
        when(bootGate.observeForClosure(org.mockito.ArgumentMatchers.any(), isNull(), eq(List.of()), eq(false)))
                .thenReturn(observation(true, Optional.empty()));

        var recheck = verifier.recheckObservedDefect("goal-1", DEFECT, null);
        assertThat(recheck.servedCleanly()).isTrue();
        assertThat(recheck.observedInputs()).isEqualTo(published).isNotEmpty();

        when(bootGate.observeForClosure(org.mockito.ArgumentMatchers.any(), isNull(), eq(List.of()), eq(false))).thenAnswer(call -> {
            files.writeFile("output/src/main/java/App.java", "class App { int changedDuringTheLook; }");
            return observation(true, Optional.empty());
        });
        assertThat(verifier.recheckObservedDefect("goal-1", DEFECT, null).observedInputs()).isEmpty();
    }

    private static BootGate.BootObservation observation(boolean served, Optional<ClaimRefutation> refutation) {
        return new BootGate.BootObservation(served, List.of(), List.of(), 0L, refutation);
    }

    private static PackageGate.PackageObservation packages(Optional<String> blocker) {
        return new PackageGate.PackageObservation(com.walpro.autobuilder.run.build.BuildResult.COMPILE_OK, blocker, false);
    }
}
