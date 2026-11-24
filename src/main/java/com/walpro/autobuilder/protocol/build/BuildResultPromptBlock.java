package com.walpro.autobuilder.protocol.build;

import com.walpro.autobuilder.core.build.BuildOutcome;
import com.walpro.autobuilder.core.build.BuildResult;
import com.walpro.autobuilder.core.build.BuildStderrLines;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;

import java.util.List;

/**
 * T4-AN-3: shared formatter for the {@code --- BUILD RESULT ---} prompt block. Consumed by
 * both the evaluation contract (was the original site, T4-AN-1) and the evolution contract.
 *
 * <p>The two audiences differ only in the closing directive: the evaluator is told to score
 * the mutation REJECTED; the evolver is told the build state is ground truth and that
 * {@code #NoDiff} is forbidden while the build is broken.</p>
 *
 * <p>Returns {@code null} when there is no signal worth showing
 * (outcome is {@code null}, {@link BuildResult#COMPILE_OK}, or {@link BuildResult#SKIPPED}).</p>
 */
public final class BuildResultPromptBlock {

    public enum Audience { EVALUATION, EVOLUTION, PLANNER }

    private static final int STDERR_LINE_LIMIT = 20;

    private BuildResultPromptBlock() {}

    /** The files the change behind the failed build wrote: this cycle's answer, else the last one. */
    static List<String> changedFiles(CycleContextData ctx) {
        var outcome = ctx.evolutionOutcome() != null && ctx.evolutionOutcome().addedOrChangedFiles() != null
                && !ctx.evolutionOutcome().addedOrChangedFiles().isEmpty() ? ctx.evolutionOutcome() : ctx.lastEvolutionOutcome();
        if (outcome == null || outcome.addedOrChangedFiles() == null) return List.of();
        return outcome.addedOrChangedFiles().stream().filter(f -> f != null && f.path() != null).map(f -> f.path()).toList();
    }

    public static String render(CycleContextData ctx, Audience audience) {
        // T4-BD: when the post-merge buildOutcome is absent or clean, fall back to the latest
        // compile-probe outcome — represents the same "build is broken" ground truth that was
        // previously laundered through EvaluationOutcome.feedbackMessage as a magic-string
        // "Compile probe failed:" prefix and rendered by a separate prompt block.
        // T4-BN-3: resolution factored into TestOnlyCompileFailure.resolveOutcome so the signal
        // emitter (ContextLineageTracker) and this renderer cannot disagree on ground truth.
        BuildOutcome outcome = com.walpro.autobuilder.core.build.TestOnlyCompileFailure.resolveOutcome(ctx);
        if (outcome == null) return null;

        // T4-BN-2 follow-up: a failure confined to test sources (main compiles) is steering, not a
        // blocker — the directive must say "fix your tests" rather than "the build is broken".
        boolean testOnly = com.walpro.autobuilder.core.build.TestOnlyCompileFailure.isTestOnly(outcome);
        // T1-HF: the outcome is a CANDIDATE's when it is the probe fallback, not the tree's own build. The probe keeps a
        // failing candidate's files only when it steers a test-only failure (CompileProbeService, the same isTestOnly);
        // any other failing candidate was rolled back, and the project as it stands compiles -- DerivedFacts.buildBroken
        // already reads it so. This block told the planner "The codebase does not compile ... your only valid
        // #SubGoalAppend is build-fix work" from such a probe, and in the T4-FK carry-throughs the planner replaced the
        // ticket's two work items with build-fix items three times (2026-11-23 22:32, 2026-11-24 14:15 and 14:20); one
        // of those items then merged an unrelated change to two files.
        boolean notKept = outcome != ctx.buildOutcome() && !testOnly;

        StringBuilder sb = new StringBuilder("--- BUILD RESULT ---\n");
        sb.append("Result: ").append(testOnly ? "TEST_COMPILE_ERROR (main compiles; tests do not)"
                : notKept ? outcome.result() + " in the last proposed change, which was NOT kept -- the project as it"
                        + " stands compiles" : outcome.result()).append("\n");
        sb.append("Command: ").append(outcome.command()).append("\n");
        sb.append("Duration: ").append(outcome.durationMs()).append("ms\n");

        if (outcome.stderrTail() != null && !outcome.stderrTail().isBlank()) {
            // Cause first: errors in files the failed change did not write follow from the ones in its own files, and
            // a tail of twenty lines once held only those (rule-extraction 2026-10-18_18-30-42; CompileErrorCauses).
            com.walpro.autobuilder.core.build.CompileErrorCauses.Split split =
                    com.walpro.autobuilder.core.build.CompileErrorCauses.of(outcome.stderrTail(), changedFiles(ctx));
            List<String> relevant = BuildStderrLines.errorLines(
                    split.causes(),
                    BuildStderrLines.Options.promptBlockTail(STDERR_LINE_LIMIT));
            if (!relevant.isEmpty()) {
                sb.append("Compiler errors (").append(relevant.size()).append(" lines):\n");
                for (String line : relevant) {
                    sb.append("  ").append(line).append("\n");
                }
            }
            if (split.note() != null) sb.append(split.note()).append("\n");
        }

        // T4-AN-5: surface the build tool's own diagnostic (captured on the failed probe) to the
        // audiences that act on it. The evaluator only scores REJECTED, so it doesn't need it.
        String diagnostic = ctx.buildDiagnostic();
        if (diagnostic != null && !diagnostic.isBlank() && audience != Audience.EVALUATION
                && !(notKept && audience == Audience.PLANNER)) {
            sb.append("\n--- BUILD DIAGNOSTIC (from the build tool itself) ---\n");
            sb.append(diagnostic).append("\n");
            sb.append("Use this to pick correct dependency coordinates/versions instead of guessing.\n\n");
        }

        if (testOnly) {
            // Main compiles — the mutation was kept. Tests are required for completion, so they must
            // be fixed, but this is not a build-broken/#NoDiff-forbidden situation.
            sb.append(switch (audience) {
                case EVALUATION -> "The main code compiles; only the test sources do not. Do NOT reject the "
                        + "mutation for this — the test break is a follow-up, not a regression of the main code.";
                case EVOLUTION -> "Your MAIN code compiles, but the TEST sources above do not (often a missing "
                        + "test dependency in pom.xml, or a test referencing a main API that changed). Fix the "
                        + "tests — they are required for completion — and add any missing test dependencies. "
                        + "You may continue main work in the same cycle; #NoDiff is allowed only if both main "
                        + "and tests are complete.";
                case PLANNER -> "Main compiles; the project's tests do not. Append a build-fix subgoal targeting "
                        + "the failing tests (and any missing test dependencies) — completion requires the tests "
                        + "to compile and pass.";
            });
            return sb.toString();
        }

        if (notKept) {
            sb.append(switch (audience) {
                case EVALUATION -> "This proposed change does not compile. Score this mutation REJECTED with a low score.";
                case EVOLUTION -> "Your last proposed change did not compile and was not kept. Your next answer MUST address"
                        + " the errors above. Do NOT respond with #NoDiff for this -- the work is not done.";
                case PLANNER -> "This is NOT build-fix work: the project as it stands compiles; only the last proposed"
                        + " change did not, and it was not kept. Keep the current work items -- the next attempt at the"
                        + " current item is shown these errors. Do not replace or remove a work item, and do not append a"
                        + " build-fix subgoal, because of them.";
            });
            return sb.toString();
        }

        sb.append(switch (audience) {
            case EVALUATION -> "The merged code does not compile. Score this mutation REJECTED with a low score; "
                    + "the next cycle should fix the compile error before introducing new functionality.";
            case EVOLUTION -> "The current code does not compile. Your mutation MUST address the diagnostic above. "
                    + "If you cannot fix the underlying compile error, do NOT respond with #NoDiff — "
                    + "the build state is ground truth.";
            case PLANNER -> "The codebase does not compile. While the build is COMPILE_ERROR, your only valid "
                    + "#SubGoalAppend is build-fix work. Do NOT remove a subgoal that carries [BUILD_FIX] metadata "
                    + "until the build passes — that subgoal protects the build invariant.";
        });
        return sb.toString();
    }
}
