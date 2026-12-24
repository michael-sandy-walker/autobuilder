package com.walpro.autobuilder.protocol.evolution;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.walpro.autobuilder.structure.DefaultProjectStructureSummarizer;
import com.walpro.autobuilder.run.evaluation.InterpretationResult;
import com.walpro.autobuilder.run.evolution.EvolutionOutcome;
import com.walpro.autobuilder.run.evolution.FileMutation;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.DerivedFacts;
import com.walpro.autobuilder.run.goal.GoalView;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.protocol.build.BuildResultPromptBlock;
import com.walpro.autobuilder.protocol.build.RolledBackPromptBlock;
import com.walpro.autobuilder.protocol.core.ContractRule;
import com.walpro.autobuilder.protocol.core.ProblemContextPromptBlocks;
import com.walpro.autobuilder.protocol.core.ProtocolUtils;

public class EvolutionProtocolContract {

    public static final String VERSION = "1.1-evolution";

    private static final List<ContractRule> STATIC_RULES = loadRules();

    /** T2-CC / T1-DO: HTTP paths, camelCase, and PascalCase identifiers extracted for surface-scan. */
    private static final Pattern HTTP_PATH_TERM = Pattern.compile("/[a-zA-Z][a-zA-Z0-9/]+");
    private static final Pattern CAMEL_IDENT_TERM = Pattern.compile("\\b[a-z][a-zA-Z]{4,}\\b");
    private static final Pattern PASCAL_IDENT_TERM = Pattern.compile("\\b[A-Z][a-zA-Z]{2,}\\b");

    /** T2-CC: common English words to exclude from the surface-scan key term set. */
    private static final Set<String> SURFACE_SCAN_STOP_WORDS = Set.of(
            "return", "returns", "response", "request", "method", "class", "field", "value",
            "object", "string", "when", "should", "given", "after", "before", "there",
            "where", "which", "their", "about", "these", "those", "other", "exist",
            "exists", "handle", "handles", "called", "contains", "mapped", "match",
            "body", "valid", "using", "store", "stores", "saved", "create", "creates",
            "result", "status", "types", "found", "items", "array", "count", "error"
    );

    /** PascalCase tokens that appear in criteria text but are NOT class names. */
    private static final Set<String> COMMON_CRITERIA_TOKENS = Set.of(
            "HTTP", "GET", "POST", "PUT", "DELETE", "PATCH", "JSON", "API",
            "Returns", "Response", "Request", "Status", "Code", "Body", "Field",
            "String", "List", "Map", "Optional", "Long", "Integer", "Boolean",
            "True", "False", "The", "This", "When", "With", "For", "From",
            "All", "Any", "Each", "No", "New", "Old", "Has", "Can", "Is"
    );

    private static final Pattern CRITERIA_CLASS_NAME = Pattern.compile("\\b([A-Z][a-zA-Z0-9]{2,})\\b");

    // Accept any fenced code block that includes a file header like:
    // ```java [src/...]
    // ```properties [src/...]
    // ```xml [pom.xml]
    // ``` [src/...]
    private static final Pattern FILE_CODE_BLOCK =
            Pattern.compile("(?ms)```[^\\n`]*\\[[^\\]\\n]+\\]\\s*\\n.*?\\n" + com.walpro.autobuilder.protocol.FencedBlocks.CLOSING_FENCE);

    /** Shared closing directive — one home so the focused and full prompt paths stay identical. */
    private static final String RESPONSE_FORMAT_FOOTER = """
        Respond with:
        - One or more edit blocks for files that already exist (only the parts you change), and code blocks for new files
        - Or one or more #Delete directives
        - Or `#NoDiff` on its own line (followed by a one-sentence explanation) if the current output already satisfies all criteria

        Do not return unchanged files.
        Do not include commentary outside code blocks (except when responding with #NoDiff).
        """;

    /**
     * T2-FG: the worked examples demonstrate FORMAT and must prescribe no ecosystem.
     *
     * <p>They used to render {@code package com.example.demo}, a web-framework controller and a
     * {@code spring-boot-starter-parent} pom. On a target whose base package is {@code com.flightsim}
     * and whose build has no such parent, that is not neutral scaffolding — it is a worked answer to
     * a different question, and it was copied: run 2026-08-28_03-51-21's artifact carried
     * {@code <artifactId>demo</artifactId>} straight from the pom example below.
     *
     * <p>The project's OWN package is not guessed here — {@code PACKAGE_COHERENCE} interpolates
     * {@code establishedBasePackage()} further down, which is where that instruction belongs. These
     * examples only show the fenced-block shape ([[feedback-no-ecosystem-jargon-in-framework-code]]).
     */
    private static List<ContractRule> loadRules() {
        return List.of(
            new ContractRule("RETURN_CHANGED_FILES",
                "Return only new or modified files in fenced code blocks. The same `[relative/path]`-in-brackets pattern works for source AND configuration files (java, xml, properties, yml, gradle, etc.) — emit each as its own fenced block with the matching language tag.",
                "```java [src/main/java/com/example/MyClass.java]\n// modified code\n```"
            ),
            new ContractRule("EDIT_EXISTING_FILES",
                "To change a file that already exists, send only the parts you change, as an edit block: each"
                        + " SEARCH part is copied EXACTLY from the file as it is now (every character, same indentation)"
                        + " and long enough to occur only once; the REPLACE part is what takes its place. Several hunks may"
                        + " follow each other in one block. Leave everything you do not mean to change out of the block --"
                        + " it stays as it is. Write a whole-file block only for a NEW file.",
                """
                ```edit [src/main/java/com/example/MyClass.java]
                <<<<<<< SEARCH
                    private static final int LIMIT = 3;
                =======
                    private static final int LIMIT = 5;
                >>>>>>> REPLACE
                ```
                """
            ),
            new ContractRule("MARK_DELETED_FILES",
                "Use #Delete [relative/path] to mark deleted files.",
                "#Delete [src/main/java/com/example/OldCode.java]"
            ),
            new ContractRule(
                    "CONFIG_FILES_WHEN_NEEDED",
                    "When the build requires a configuration file (e.g. pom.xml, build.gradle, application.properties), emit it as a fenced block with the appropriate language tag and the file's relative path in square brackets, exactly like a source file. Do NOT skip a config file because it is not a .java source — the build needs it to compile your code. Emit the configuration file alongside the source files in the same response.",
                    """
                    ```xml [pom.xml]
                    <?xml version="1.0" encoding="UTF-8"?>
                    <project xmlns="http://maven.apache.org/POM/4.0.0">
                        <modelVersion>4.0.0</modelVersion>
                        <groupId>com.example</groupId>
                        <artifactId>example</artifactId>
                        <version>0.0.1-SNAPSHOT</version>
                        <properties>
                            <maven.compiler.release>21</maven.compiler.release>
                            <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
                        </properties>
                        <dependencies>
                            <!-- Declare exactly the artifacts this project's own code imports. -->
                        </dependencies>
                    </project>
                    ```
                    """
            ),
            new ContractRule("NO_EXPLANATIONS",
                "Do not include explanations or commentary outside code blocks.",
                "WRONG: Here is the updated file."
            ),
            new ContractRule("INCLUDE_AT_LEAST_ONE_CHANGE",
                "You must include at least one modified or deleted file.",
                "#Delete [...] or ```java [...]``` required"
            ),
            new ContractRule("AVOID_REPETITION",
                "Avoid repeating identical code or structure from your previous response. Recombination is triggered due to stagnation or low score improvement.",
                "If your last suggestion was: ```java [src/Foo.java] public class Foo { }```, then do not return the exact same file again unless it is meaningfully improved."
            ),
            new ContractRule("STRUCTURAL_VARIATION_ON_RECOMBINE",
                "When recombination is triggered, propose structurally different code or file layouts.",
                "Example: Replace class-based implementation with functional pattern or split one file into multiple."
            ),
            new ContractRule("FINGERPRINT_VARIATION_REQUIRED",
                "Avoid regenerating output with identical fingerprint. Mutation lineage must show structural evolution.",
                "Example: Do not return the exact same file with whitespace-only edits."
            ),
            new ContractRule("ALLOW_FILE_COUNT_CHANGE",
                "During recombination, you may freely split, merge, or consolidate files.",
                "Example: Merge `Foo.java` and `Bar.java` into a new `FooBarUtils.java`"
            ),
            new ContractRule(
                    "PROBLEM_TARGETING",
                    "If a PROBLEM CONTEXT block is present and OpenProblemsInScope > 0, your mutation must target resolving those problems. Prefer edits in files referenced by keywords (path:...). Avoid unrelated refactors.",
                    """
                    ```java [src/main/java/com/example/Example.java]
                    package com.example;
        
                    public class Example {
        
                        // Edit the file the problem keywords name, and only that.
                        public String describe() {
                            return "value";
                        }
                    }
                    ```
                    """
            ),
            new ContractRule(
                    "BLOCKERS_ONLY",
                    "If BlockingInScope > 0, focus exclusively on blocker-related changes. Do not introduce new features or cosmetic refactors unrelated to the blocker keywords.",
                    """
                    ```java [src/main/java/com/example/Example.java]
                    package com.example;
        
                    public class Example {
        
                        // Focused change addressing blocker keyword(s) without unrelated edits
                        public String describe() {
                            return "value";
                        }
                    }
                    ```
                    """
            ),
            new ContractRule(
                    "KEYWORD_ANCHORING",
                    "Explicitly align your code changes with at least one problem keyword by changing the structure that plausibly caused it (e.g., reduce redundancy for REDUNDANT_OUTPUT, introduce meaningful structural change for NO_MEANINGFUL_CHANGE). Do not repeat prior fingerprints.",
                    """
                    ```java [src/main/java/com/example/Example.java]
                    package com.example;
        
                    public class Example {
        
                        // NO_MEANINGFUL_CHANGE answered with real structure: the repeated literal
                        // becomes a single named constant.
                        private static final String VALUE = "value";
        
                        public String describe() {
                            return VALUE;
                        }
                    }
                    ```
                    """
            )
        );
    }

    public static List<ContractRule> rules() {
        return STATIC_RULES;
    }

    public static String asPromptBlock() {
        return ProtocolUtils.formatRulesBlock("EVOLUTION PROTOCOL CONTRACT v" + VERSION, rules());
    }

    public static String getSystemPrompt() {
        return "You are an autonomous code evolution agent.\n\n" + asPromptBlock();
    }

    public static String getUserPrompt(CycleContextData input, InterpretationResult result) {
        return getUserPrompt(input, result, input.hasOpenRequest(BasicSignals.DIVERGENCE_REQUEST));
    }

    /** Overload with deployment-default headroom — production callers pass the configured value. */
    public static String getUserPrompt(CycleContextData input, InterpretationResult result, boolean divergent) {
        return getUserPrompt(input, result, divergent,
                com.walpro.autobuilder.client.PromptTokenBudget.DEFAULT_PROMPT_HEADROOM_TOKENS);
    }

    public static String getUserPrompt(CycleContextData input, InterpretationResult result, boolean divergent,
            int promptHeadroomTokens) {
        return getUserPrompt(input, result, divergent, promptHeadroomTokens, path -> false);
    }

    /** @param isProtected T4-CQ: operator-protected paths, so no block advises editing one. */
    public static String getUserPrompt(CycleContextData input, InterpretationResult result, boolean divergent,
            int promptHeadroomTokens, java.util.function.Predicate<String> isProtected) {
        return getUserPrompt(input, result, divergent, promptHeadroomTokens, isProtected, false);
    }

    /**
     * @param treeTestsRan T6-T: whether the suite compiled and ran on the tree as it is now -- only then is a
     *                     work item that names its test shown that test's files alone (SubgoalSourcePromptBlock).
     */
    public static String getUserPrompt(CycleContextData input, InterpretationResult result, boolean divergent,
            int promptHeadroomTokens, java.util.function.Predicate<String> isProtected, boolean treeTestsRan) {
        return getUserPrompt(input, result, divergent, promptHeadroomTokens, isProtected, treeTestsRan, java.util.Map.of());
    }

    /**
     * @param failingPath T6-T: the project types the failing tests' traces ran through, with the methods they ran --
     *                    so the files the trace points into are shown (SubgoalSourcePromptBlock).
     */
    public static String getUserPrompt(CycleContextData input, InterpretationResult result, boolean divergent,
            int promptHeadroomTokens, java.util.function.Predicate<String> isProtected, boolean treeTestsRan,
            java.util.Map<String, List<String>> failingPath) {
        return getUserPrompt(input, result, divergent, promptHeadroomTokens, isProtected, treeTestsRan, failingPath,
                path -> false);
    }

    /**
     * @param unchangedSinceAdoption T4-FL: the files of an adopted tree nothing has changed since adoption; the surface
     *                               scan does not count words in them as the work being present.
     */
    public static String getUserPrompt(CycleContextData input, InterpretationResult result, boolean divergent,
            int promptHeadroomTokens, java.util.function.Predicate<String> isProtected, boolean treeTestsRan,
            java.util.Map<String, List<String>> failingPath,
            java.util.function.Predicate<String> unchangedSinceAdoption) {
        // T4-BN-3: while TEST_REPAIR_FOCUS is active, replace the full ~15-section prompt with a
        // trimmed one so a test-only compile break gets high salience instead of competing as one
        // diagnostic among many (low-salience diagnostics measured at ~0.08 adherence). Sits ON
        // TOP of the no-gate foundation (T4-BN-2) — main still isn't gated; this only changes what
        // the evolution prompt asks for this cycle.
        if (DerivedFacts.testRepairFocus(input)) {
            String focused = renderFocusedTestRepairPrompt(input);
            if (focused != null) return focused;
            // Signal present but the resolved outcome is no longer test-only-shaped (stale/racing
            // context) — fall through to the normal full-assembly path below.
        }
        StringBuilder prompt = new StringBuilder();

        String projectSummary = input.projectSummary();
        if (projectSummary == null || projectSummary.isBlank()) {
            projectSummary = "(no project summary available yet)";
        } else {
            projectSummary = boundedSummary(projectSummary, focusText(input),
                    Math.max(SUMMARY_MIN_TOKENS, promptHeadroomTokens / SUMMARY_SHARE));
        }

        String diffSummary = "(no diff available yet)";
        if (input.projectDiff() != null) {
            String s = input.projectDiff().summary();
            if (!s.isBlank()) {
                diffSummary = s;
            }
        }

        prompt.append("""
            Current Goal: %s (Id: %s)
            Current SubGoal: %s (Id: %s)

            Remaining Subgoals:
            %s

            Completed Subgoals:
            %s

            Structure Summary:
            %s

            Diff Summary (Last Accepted vs Current):
            %s

            Structure of your previous evolution proposal (files + declarations you already emitted — do not regenerate the same shape):
            %s

            """.formatted(
            input.currentGoalDescription() == null ? "(none)" : input.currentGoalDescription(), input.currentGoalId() == null ? "(none)" : input.currentGoalId(),
            input.currentSubGoalDescription() == null ? "(none)" : input.currentSubGoalDescription(), input.currentSubGoalId() == null ? "(none)" : input.currentSubGoalId(),
            formatGoalList(input.remainingGoals()),
            formatGoalList(input.completedGoals()),
            projectSummary,
            diffSummary,
            formatLastRawOutput(input.lastEvolutionOutcome())
        ));

        // T4-AN-3: surface ground-truth build state to the evolver so it cannot hallucinate
        // that a missing build artifact (e.g. pom.xml) is present. Same formatter the evaluator
        // uses, with an evolver-appropriate closing directive that forbids #NoDiff while broken.
        String buildBlock = BuildResultPromptBlock.render(input, BuildResultPromptBlock.Audience.EVOLUTION);
        if (buildBlock != null) {
            prompt.append(buildBlock).append("\n\n");
        }

        // T1-DX: surface previous-cycle rollback observations — the LLM has no other way to know
        // that the last mutation was reverted because rollback restored buildOutcome to OK.
        String rolledBackBlock = RolledBackPromptBlock.render(input);
        if (rolledBackBlock != null) {
            prompt.append(rolledBackBlock).append("\n\n");
        }

        // T4-BA: surface a previous-cycle package-fragmentation rejection so the LLM stops
        // re-proposing the same type-in-two-packages split (the guard rejected it pre-write,
        // so there is no compile error or rollback observation to signal it otherwise).
        String fragmentationBlock = PackageFragmentationPromptBlock.render(input);
        if (fragmentationBlock != null) {
            prompt.append(fragmentationBlock).append("\n\n");
        }

        // T4-BX: relay the authored reasons the evaluator + heuristics gave for rejecting the
        // previous attempt so the LLM knows what NOT to repeat (it otherwise sees none of them).
        String rejectionBlock = RejectionFeedbackPromptBlock.render(input);
        if (rejectionBlock != null) {
            prompt.append(rejectionBlock).append("\n\n");
        }

        // T2-DT: surface structured author-error diagnostics + hint text from the previous
        // cycle's rolled-back probe. Complementary to the raw stderr block above — this layer
        // adds classification + targeted guidance for AUTHOR_ERROR shapes only.
        // T2-DV: the block sizes itself to the headroom actually remaining at this point in
        // assembly (later-appended sections ride on the response reserve's slack, as before).
        String compileDiagBlock = CompileDiagnosticPromptBlock.render(input,
                promptHeadroomTokens - com.walpro.autobuilder.client.PromptTokenBudget.estimateTokens(prompt));
        if (compileDiagBlock != null) {
            prompt.append(compileDiagBlock).append("\n\n");
        }

        if (result != null) {
            prompt.append("""
                --- MUTATION DIFF SIGNALS LAST EVALUATION ---
                Delta Score (Δ): %.4f (%.3f → %.3f)
                Fingerprint Repeated: %s

                """.formatted(
                result.delta(),
                result.previous(),
                result.current(),
                result.fingerprintRepeated() ? "true" : "false"
            ));
        }

        prompt.append(ProblemContextPromptBlocks.asPromptBlock(
                input.problemContext(),
                input.currentGoalId(),
                input.currentSubGoalId()
        ));
        prompt.append("\n");

        // T3-BW: the odd-one-out fact. Fires ONLY when a type's annotation set is a strict subset
        // of what every peer carries, so this block is absent on a consistent artifact — the lean
        // conditional shape the prompt audit favours over an unconditional payload. It exists
        // because the loop cannot observe runtime: a type that compiles but was never registered
        // looks finished to evolution, which then reports #NoDiff forever (T2-ES).
        var wiringAnalyzer = new com.walpro.autobuilder.structure.WiringFactsAnalyzer();

        // T3-BX: the analyzer has been computing the cause of this project's most persistent
        // artifact defect — a wrong response status — and sending it only to the criteria verifier.
        // Measured on run 2026-07-28_23-16-15's own output it reports "requests validation of Loan
        // but Loan declares no field constraint annotations", which is exactly why POST /loans
        // answered 500 where the spec asks for 400, while the one analyzer path that reached this
        // prompt returned nothing on that same tree. Evolution is the agent that can act on it.
        List<String> statusRisks = wiringAnalyzer.statusRiskFacts(input.previousOutput());
        if (!statusRisks.isEmpty()) {
            prompt.append("STATUS-PATH FACTS — how this code currently turns input into a response status:\n");
            for (String f : statusRisks) prompt.append("- ").append(f).append("\n");
            prompt.append("Where a gap is named above, a requirement asking for a specific status on bad or "
                    + "absent input cannot be met while it holds — close that gap rather than re-writing the "
                    + "surrounding code. Where a mapping is reported as in place, it already works.\n\n");
        }

        // T4-DA: the specification clauses the plan as a whole never articulates. Evolution sees
        // one work item at a time and cannot otherwise tell that satisfying it leaves a stated
        // requirement unwritten — the frozen runs of 2026-07-30 failed on exactly such clauses
        // ("404 if either not found", "at most 3 active loans — 422 if exceeded") while every
        // individual work item looked well served.
        String seedCoverage = com.walpro.autobuilder.protocol.coverage.SeedCoverageBlock.render(
                input.seedCoverage(), com.walpro.autobuilder.protocol.coverage.SeedCoverageBlock.Audience.EVOLUTION);
        if (seedCoverage != null) prompt.append(seedCoverage).append("\n");
        // T4-EK slice (c): how work on this project is done, where its obligations say so beyond the specification.
        String workRules = com.walpro.autobuilder.protocol.rules.WorkRulesBlock.render(input.workRules());
        if (workRules != null) prompt.append(workRules).append("\n");

        // T3-BW reports a type whose ANNOTATIONS differ from its peers'; T3-BZ reports one whose
        // PLACEMENT does. Same block on purpose: both say "this type disagrees with the project's
        // own majority", and one enumerated, name-anchored list is the shape that survives the
        // prompt audit (T4-AP) — two headers for one idea would not.
        List<String> wiringAnomalies = new java.util.ArrayList<>(
                wiringAnalyzer.peerAnnotationAnomalies(input.previousOutput()));
        wiringAnomalies.addAll(wiringAnalyzer.peerPlacementAnomalies(input.previousOutput()));
        if (!wiringAnomalies.isEmpty()) {
            prompt.append("STRUCTURAL ANOMALY — a type disagrees with every one of its peers:\n");
            for (String a : wiringAnomalies) prompt.append("- ").append(a).append("\n");
            prompt.append("If a required behaviour is reported missing while its code appears present, "
                    + "or a type cannot be found although it exists, this difference is the likeliest "
                    + "cause — correct it rather than re-writing the code.\n\n");
        }

        // T4-EH: a component outside the packages the application scans compiles, boots and is
        // never registered, so its paths answer 404 and nothing in the logs says why. Absent on
        // a tree whose components are all reachable.
        List<String> scanReach = wiringAnalyzer.unscannedComponentFacts(input.previousOutput());
        if (!scanReach.isEmpty()) {
            prompt.append("COMPONENT DISCOVERY — code the application will never pick up as placed:\n");
            for (String f : scanReach) prompt.append("- ").append(f).append("\n");
            prompt.append("To move a file, write it at its new path with the new package declaration and "
                    + "#Delete its old path in the same response.\n\n");
        }

        // T4-BD: lastCompileErrorsBlock retired; BuildResultPromptBlock above now renders the
        // probe-broken surface (consulting ctx.lastProbeOutcome() when buildOutcome is absent).

        // T4-BB (steering variant): when the probe stderr names a missing constructor or method
        // on a type that already exists in output/, direct the LLM to edit the callee (where the
        // member belongs) instead of the caller (where it tried to use the member). Sister to
        // missingSymbolsBlock — that block targets whole missing classes; this one targets
        // missing members on existing classes.
        String missingMembers = MissingMemberPromptBlock.render(input, isProtected);
        if (missingMembers != null) {
            prompt.append(missingMembers).append("\n\n");
        }

        // T1-FR: the class-side counterpart, and the larger half — a missing MEMBER is relayed as
        // an author error, while a missing TYPE is classified deferrable and handed to the
        // injector, which stubs it silently. So the model was never told it had referenced a type
        // nothing defines: it re-proposed the caller, the injector re-stubbed the callee, and the
        // pair never converged. The block that once covered this ("missingSymbolsBlock", named in
        // the comment above) was retired with T4-BD and nothing replaced it.
        String missingTypes = MissingTypePromptBlock.render(input);
        if (missingTypes != null) {
            prompt.append(missingTypes).append("\n\n");
        }

        // T2-FD: the same diagnostic shape the member block deliberately stays silent on. It reads
        // as a missing method and is not one — the caller chained a container method onto a plain
        // value — so the advice is the opposite of the block above and lives apart from it.
        String unwrapped = UnwrappedContainerPromptBlock.render(input);
        if (unwrapped != null) {
            prompt.append(unwrapped).append("\n\n");
        }

        boolean repeated  = input.hasOpenRequest(BasicSignals.REPETITION_DETECTED);

        if (!divergent && repeated) {
            prompt.append("""
        Repetition Detected:
        Your latest evolution response appears structurally identical to a previous cycle.

        Refer specifically to the diff summary and the last accepted variant shown above.
        Propose a modification that meaningfully changes:
        - method signatures,
        - class structure,
        - responsibilities,
        - or file composition.

        Do NOT regenerate the same code. Use the provided structural summary and diff
        to identify which parts have remained unchanged and target those areas.
        """);
        }

        if (divergent && !repeated) {
            prompt.append("""
        Divergence Mode Triggered:
        The system detected stagnation. You must alter the structure beyond refinements.

        Use the provided:
        - structural summary,
        - diff summary,
        - the structure of your previous proposal shown above,
        - and subgoal context

        to propose a meaningfully different approach.
        This may involve reorganizing classes, extracting new components,
        or introducing alternate design patterns.

        Base your divergence on the actual patterns visible in the summaries above.
        """);
        }

        if (divergent && repeated) {
            prompt.append("""
        Escalated Divergence Required:
        Divergent evolution was requested but the output still repeated earlier patterns.

        Review the following context provided above:
        - The structure of your previous evolution proposal
        - Structural summary
        - Diff summary
        - Completed and remaining subgoals

        Identify patterns that have not changed across the last cycles and
        propose a fundamentally different structural direction.

        You may:
        - replace entire class layouts,
        - introduce new abstractions,
        - split or merge files based on the existing ones,
        - or reorganize modules according to the summaries provided.

        Your output must differ significantly from BOTH the structure of your
        previous proposal and the structural summary already shown.
        """);
        }

        if (input.hasOpenRequest(BasicSignals.SCORE_PLATEAU)) {
            int plateauN = input.plateauCycles();
            prompt.append("""
        Score Plateau Detected:
        The evaluation score has been flat (within \u00b10.03) for %d consecutive accepted mutations.
        The current approach is not producing measurable improvement.

        Attempt a structurally different implementation: change method names, class structure,
        file composition, or design patterns rather than refining the same code.
        """.formatted(plateauN));
        }

        List<String> heuristicWarnings = input.persistentHeuristicWarnings();
        if (heuristicWarnings != null && !heuristicWarnings.isEmpty()) {
            prompt.append("--- PERSISTENT HEURISTIC WARNINGS ---\n");
            prompt.append("The following structural issues have been flagged at critical confidence ");
            prompt.append("for multiple consecutive cycles. Your mutation MUST address them:\n\n");
            for (String warning : heuristicWarnings) {
                prompt.append("• ").append(warning).append("\n");
            }
            prompt.append("\n");
        }

        prompt.append("""
            --- INTERPRETATION CONTEXT (previous cycle) ---
            %s

            """.formatted(interpretationContext(input)));

        String basePackage = input.establishedBasePackage();
        if (basePackage != null && !basePackage.isBlank()) {
            prompt.append("""
                --- PACKAGE CONSTRAINT ---
                This project already has Java files under the package `%s`.
                All generated Java files MUST use `%s` or a sub-package of it.
                Do NOT introduce a different top-level package.

                PACKAGE COHERENCE RULE — keep the package tree organised by responsibility:
                  • Files with DIFFERENT responsibilities (e.g. data shape, behaviour, orchestration, I/O)
                    should live in DIFFERENT sub-packages of `%s`.
                  • Pick sub-package names that describe the responsibility of the classes inside.
                  • Within this project, use the SAME sub-package for the SAME responsibility every time —
                    do not split files of one responsibility across multiple sub-packages.
                  • Do NOT collapse unrelated responsibilities into one sub-package just because that
                    sub-package already exists. Create a new sub-package instead.
                  • If a sub-package matching the new file's responsibility already exists under
                    `%s`, put the new file there.

                """.formatted(basePackage, basePackage, basePackage, basePackage));
        }

        String criteriaProgress = criteriaProgressBlock(input);
        if (criteriaProgress != null) {
            prompt.append(criteriaProgress);
            prompt.append("\n");
        }

        String requiredFiles = requiredFilesBlock(input);
        if (requiredFiles != null) {
            prompt.append(requiredFiles);
            prompt.append("\n");
        }

        // T4-CQ: the files the subgoal names, as they are -- the structure summary alone gives a model
        // told to keep a file's declarations only their names (see SubgoalSourcePromptBlock).
        String subgoalSource = SubgoalSourcePromptBlock.render(input,
                promptHeadroomTokens - com.walpro.autobuilder.client.PromptTokenBudget.estimateTokens(prompt), isProtected,
                treeTestsRan, failingPath);
        if (subgoalSource != null) {
            prompt.append("\n").append(subgoalSource).append("\n");
        }

        String implStatus = currentImplementationStatusBlock(input, unchangedSinceAdoption);
        if (implStatus != null) {
            prompt.append(implStatus);
            prompt.append("\n\n");
        }

        // T3-BO/T3-BQ (2026-07-16): the evolution-side PLAN CONTEXT block was removed. Its
        // "Focus ONLY on this subgoal — do not implement upcoming siblings" instruction was
        // inert-to-harmful: the local model ignores evolution-prompt scope directives when a
        // cross-file type is needed to compile (2026-04-21 14-file merge; the naming-consistency
        // A/B, 0/6), and under depth-first decomposition (T2-EI) the planner already hands
        // evolution one dependency-ordered subgoal at a time, so a dependent's dependencies are
        // completed siblings rather than "upcoming" ones the block would tell it not to build.
        // The evaluation-side block (do-not-penalise-for-absent-upcoming-sibling-work) is the
        // validated-useful half and stays in EvaluationProtocolContract.

        prompt.append(RESPONSE_FORMAT_FOOTER);

        return prompt.toString();
    }

    /**
     * T4-BN-3: focused test-repair prompt. Trims the normal ~15-section assembly to just the
     * build-error diagnostic, the pom, and a directive to fix the tests before anything else.
     * Returns null when {@link BuildResultPromptBlock} finds nothing to render (the resolved
     * outcome is no longer test-only-shaped) — caller falls back to the full prompt.
     */
    private static String renderFocusedTestRepairPrompt(CycleContextData input) {
        // Re-check against the same resolution the signal was derived from — the signal and the
        // outcome it was set from are always produced together in ContextLineageTracker, but this
        // keeps the invariant self-checking rather than trusting caller discipline.
        if (!com.walpro.autobuilder.run.build.TestOnlyCompileFailure.isTestOnly(input)) return null;
        String buildBlock = BuildResultPromptBlock.render(input, BuildResultPromptBlock.Audience.EVOLUTION);
        if (buildBlock == null) return null;

        StringBuilder sb = new StringBuilder();
        sb.append("""
            --- FOCUSED TEST-REPAIR MODE ---
            Your only job this cycle is to make the project's tests compile. Do not add new
            features, refactor unrelated code, or work on any other part of the subgoal until
            the tests below compile cleanly.

            """);
        sb.append("Current Goal: %s\nCurrent SubGoal: %s\n\n".formatted(
                input.currentGoalDescription() == null ? "(none)" : input.currentGoalDescription(),
                input.currentSubGoalDescription() == null ? "(none)" : input.currentSubGoalDescription()));
        sb.append(buildBlock).append("\n\n");

        String pom = input.previousOutput() != null ? input.previousOutput().get("pom.xml") : null;
        if (pom != null && !pom.isBlank()) {
            sb.append("--- pom.xml (current on disk) ---\n```xml\n").append(pom).append("\n```\n\n");
        }

        sb.append("""
            Two different situations produce a test that does not compile — treat them differently:

            1. TEST-INFRA BREAK: the test itself is broken — a missing test-framework dependency in
               the build file, an import that no longer resolves, or a reference to something that
               was renamed or moved. Fix: repair the test file and/or the build file (pom.xml) so it
               compiles again.

            2. TEST-AHEAD-OF-MAIN: the test's own logic is fine, but it references a class, method,
               or field in the main source that does not exist yet — the test was legitimately
               written before the implementation (test-first). Fix: build the missing piece in the
               main source. Do NOT delete, comment out, or weaken the test's assertions to make it
               compile — a hollowed-out test that always passes is worse than a test that fails to
               compile.

            Read the compiler error carefully to tell them apart: an error naming a class, method,
            or field that a main-source file is supposed to provide is case 2 (build it). An error
            about the test file's own imports, dependencies, or syntax is case 1 (fix the test).

            """);
        sb.append(RESPONSE_FORMAT_FOOTER);
        return sb.toString();
    }

    public static boolean isValidResponse(String rawContent) {
        if (rawContent == null || rawContent.isBlank()) return false;
        String content = EvolutionResponseParser.normalizeFileHeaders(rawContent);

        boolean containsCodeBlock = FILE_CODE_BLOCK.matcher(content).find();
        boolean containsDeletion = content.contains("#Delete [");
        // T2-CC: #NoDiff on its own line is a valid no-op response
        boolean containsNoDiff = content.lines().anyMatch(line -> line.trim().equals("#NoDiff"));

        return containsCodeBlock || containsDeletion || containsNoDiff;
    }

    private static final Pattern ANY_FENCE_OPENING = Pattern.compile("(?m)^[ \\t]*```([^\\n]*)$");

    /**
     * T4-CQ: what a rejected answer got wrong, said so the model can correct it. Null for an
     * answer {@link #isValidResponse} accepts.
     */
    public static String describeMismatch(String rawContent) {
        if (isValidResponse(rawContent)) return null;
        if (rawContent == null || rawContent.isBlank()) return "the answer was empty";
        var fence = ANY_FENCE_OPENING.matcher(EvolutionResponseParser.normalizeFileHeaders(rawContent));
        if (fence.find()) {
            String opening = fence.group(1).strip();
            if (opening.contains("[")) {
                return "a code block opens with `" + "```" + opening + "` but is never closed with ```";
            }
            return "a code block opens with `" + "```" + opening + "`, which names no file -- every block"
                    + " must open with the language and the file's path in brackets on the SAME line,"
                    + " for example ```java [src/test/java/org/sample/WidgetTest.java]";
        }
        return "it contains no file block (```java [path/to/File.java]), no #Delete [path] line"
                + " and no #NoDiff line";
    }

    private static String formatGoalList(List<? extends GoalView> goals) {
        if (goals == null || goals.isEmpty()) return "(none)";
        return goals.stream()
                .map(g -> "- %s: %s".formatted(g.getId(), g.getDescription()))
                .collect(Collectors.joining("\n"));
    }

    /**
     * T2-EP surface 2: the anti-repetition and divergence directives need the STRUCTURE of the
     * previous proposal — which files, which declarations — to tell the model what shape not to
     * regenerate. They do not need the full previous source echoed back verbatim (measured at
     * ~800–1,100 est tokens/call of duplicated code). Render a per-file declaration digest from
     * the already-parsed mutations instead of {@code outcome.rawResponse()}. Falls back to a capped
     * raw excerpt only when nothing parsed (a malformed prior response) so the divergence signal
     * is never fully lost.
     */
    static String formatLastRawOutput(EvolutionOutcome outcome) {
        if (outcome == null) return "(none)";
        // T6-T: a discarded answer changed nothing, and its text is not what the files say. Ladder-rows run
        // 2026-10-05_12-25-01 relayed one here verbatim -- an edit whose SEARCH part quoted an earlier draft of
        // a method -- while the file itself was left out of the prompt; the model copied the relay back ten
        // answers in a row, each discarded for the same SEARCH text.
        if (outcome.discarded()) {
            String why = outcome.summary().substring(EvolutionOutcome.INVALID_PREFIX.length()).strip();
            if (why.length() > 400) why = why.substring(0, 400) + "...";
            return "(nothing was applied: your previous answer was discarded unread -- " + why
                    + ". Its text is not what the files say; copy each SEARCH part from the files as this prompt shows them.)";
        }

        StringBuilder sb = new StringBuilder();
        List<FileMutation> files = outcome.addedOrChangedFiles();
        if (files != null) {
            for (FileMutation f : files) {
                if (f == null || f.path() == null) continue;
                String content = f.content();
                long lines = content == null ? 0 : content.lines().count();
                sb.append("  [").append(f.path()).append("]  (").append(lines).append(" lines)\n");
                for (String decl : DefaultProjectStructureSummarizer.summarizeContent(content)) {
                    sb.append("  ").append(decl).append("\n");
                }
            }
        }
        List<String> deleted = outcome.deletedFiles();
        if (deleted != null) {
            for (String d : deleted) {
                if (d != null && !d.isBlank()) sb.append("  #Delete [").append(d).append("]\n");
            }
        }
        if (outcome.noOp()) {
            sb.append("  #NoDiff (you reported the current output already satisfies the criteria)\n");
        }

        if (sb.isEmpty()) {
            String raw = outcome.rawResponse();
            if (raw == null || raw.isBlank()) return "(none)";
            raw = raw.trim();
            return raw.length() <= 600 ? raw : raw.substring(0, 600) + "\n… (truncated)";
        }
        return sb.toString().stripTrailing();
    }

    private static String interpretationContext(CycleContextData ctx) {
        if (ctx == null) return "(none)";
        String summary = ctx.interpretationSummary();
        String directives = ctx.interpretationDirectives();
        if ((summary == null || summary.isBlank()) && (directives == null || directives.isBlank())) return "(none)";
        StringBuilder sb = new StringBuilder();
        if (summary != null && !summary.isBlank()) sb.append("Summary: ").append(summary.trim());
        if (directives != null && !directives.isBlank()) {
            if (!sb.isEmpty()) sb.append("\n");
            sb.append("Directives: ").append(directives.trim());
        }
        return sb.toString();
    }

    // T4-BD: lastCompileErrorsBlock + criticalErrorsBlock removed. The probe-broken surface
    // is now rendered by BuildResultPromptBlock.render(ctx, EVOLUTION), which consults
    // ctx.lastProbeOutcome() when ctx.buildOutcome() is null/COMPILE_OK. The "Compile probe
    // failed:" magic-string contract on EvaluationOutcome.feedbackMessage is gone.

    /**
     * T2-BN: builds a CRITERIA PROGRESS block showing which acceptance criteria are already
     * banked (✓) and which are still unmet (✗), so the evolution agent focuses its mutation
     * on the remaining gap rather than re-implementing already-satisfied criteria.
     * Returns null when no cumulative status is available yet.
     */
    static String criteriaProgressBlock(CycleContextData input) {
        Map<Integer, Boolean> status = input.cumulativeCriteriaStatus();
        if (status == null || status.isEmpty()) return null;

        List<String> criteria = input.currentSubGoalCriteria();
        // T1-GU: the criteria the specification did not state (T1-GS's AUTHORED stamp) are guidance here too.
        // Before, an advisory criterion was the one the mutation was told to focus on (2026-11-17/18: "Create
        // AlternatingPair.java" for a record the ticket wanted nested, in every forward run).
        Set<Integer> advisory = input.currentSubGoalAuthoredCriteria() == null
                ? Set.of() : input.currentSubGoalAuthoredCriteria();

        StringBuilder sb = new StringBuilder("--- CRITERIA PROGRESS ---\n");
        int count = criteria != null ? criteria.size() : status.size();
        boolean anyAdvisory = false;
        for (int i = 0; i < count; i++) {
            // T1-IC: results are numbered from 1, as every writer numbers them (criterion [i + 1] is at key i + 1).
            Boolean passed = status.get(i + 1);
            String text = (criteria != null && i < criteria.size()) ? criteria.get(i) : "(unknown criterion)";
            boolean isAdvisory = criteria != null && advisory.contains(i + 1);
            anyAdvisory |= isAdvisory;
            String mark = isAdvisory ? ADVISORY_MARK : "";
            if (Boolean.TRUE.equals(passed)) {
                sb.append("[").append(i + 1).append("] \u2713 ").append(mark).append(text).append("  \u2190 already satisfied\n");
            } else if (isAdvisory) {
                sb.append("[").append(i + 1).append("] \u2717 ").append(mark).append(text).append("  \u2190 unmet; advisory\n");
            } else {
                sb.append("[").append(i + 1).append("] \u2717 ").append(text).append("  \u2190 still unmet; focus your mutation here\n");
            }
        }
        if (anyAdvisory) {
            sb.append("A criterion marked (advisory) was added during planning; the specification does not state it. ")
              .append("Do not change correct work to meet it; where it disagrees with the specification or the root ")
              .append("goal, they decide.\n");
        }
        return sb.toString();
    }

    /** T1-GU: the evaluator's mark (T1-GS), so both prompts name an advisory criterion the same way. */
    static final String ADVISORY_MARK = com.walpro.autobuilder.protocol.evaluation.EvaluationProtocolContract.ADVISORY_MARK;

    /**
     * T2-BS: builds a REQUIRED FILES block when the current subgoal's acceptance criteria
     * reference class names that map to ≥2 distinct files already in the project.
     * Tells the LLM which files it must emit code blocks for in this cycle.
     * T2-BX: extends each existing file entry with a structural summary of its public
     * declarations so the evolution agent does not clobber them.
     */
    static String requiredFilesBlock(CycleContextData input) {
        List<String> criteria = input.currentSubGoalCriteria();
        if (criteria == null || criteria.size() < 2) return null;

        Map<String, String> prev = input.previousOutput();
        if (prev == null || prev.isEmpty()) return null;

        Set<String> filePaths = new LinkedHashSet<>();
        for (String criterion : criteria) {
            Matcher m = CRITERIA_CLASS_NAME.matcher(criterion);
            while (m.find()) {
                String className = m.group(1);
                if (COMMON_CRITERIA_TOKENS.contains(className)) continue;
                String suffix = "/" + className + ".java";
                prev.keySet().stream()
                        .filter(p -> p.endsWith(suffix))
                        .findFirst()
                        .ifPresent(filePaths::add);
            }
        }

        if (filePaths.size() < 2) return null;

        StringBuilder sb = new StringBuilder();
        sb.append("--- REQUIRED FILES ---\n");
        sb.append("This subgoal requires changes to the following files. ");
        sb.append("Your response MUST include a code block for each:\n\n");

        boolean anyExisting = false;
        for (String path : filePaths) {
            String fileName = path.substring(path.lastIndexOf('/') + 1);
            String content = prev.get(path);
            if (content != null && !content.isBlank()) {
                anyExisting = true;
                sb.append(fileName).append("  [EXISTS]\n");
                List<String> decls = DefaultProjectStructureSummarizer.summarizeContent(content);
                for (String decl : decls) {
                    sb.append(decl).append("\n");
                }
                sb.append("\n");
            } else {
                sb.append("- ").append(path).append("\n");
            }
        }

        if (anyExisting) {
            sb.append("For files marked [EXISTS], send an edit block with only the parts you change (a");
            sb.append(" SEARCH part copied exactly from the file, then its REPLACE). If you do write such a file whole,");
            sb.append(" it MUST include all existing declarations shown above plus your new additions."
                    + " Do NOT omit existing methods or handlers.\n");
        }

        return sb.toString().stripTrailing();
    }

    /** T4-FL: the structure summary's share of the prompt's headroom, and the least it gets. */
    static final int SUMMARY_SHARE = 4;
    static final int SUMMARY_MIN_TOKENS = 1500;

    /**
     * T4-FL: the structure summary within a share of the prompt. A summary that fits is returned unchanged (a project the
     * loop builds stays as it was). One that does not keeps the outline of the files the work names, by their class name
     * in the subgoal, its criteria or the goal, and lists every other file by its path only; if even that does not fit,
     * the other paths become a count.
     *
     * <p>T4-FG attempt 2026-11-23_20-21-54 on a copy of Autobuilder's own code (287 files): the summary alone was about
     * 35,000 tokens against a 32,768-token window. The source of the method to change got no budget at all, and the
     * model answered 'already implemented' to the end of the prompt, which was the only part left.
     */
    static String boundedSummary(String summary, String focus, int maxTokens) {
        if (summary == null || com.walpro.autobuilder.client.PromptTokenBudget.estimateTokens(summary) <= maxTokens) {
            return summary;
        }
        List<List<String>> blocks = new ArrayList<>();
        for (String line : summary.split("\n")) {
            if (line.isBlank()) continue;
            if (!Character.isWhitespace(line.charAt(0)) || blocks.isEmpty()) blocks.add(new ArrayList<>());
            blocks.get(blocks.size() - 1).add(line);
        }
        Set<String> words = new java.util.HashSet<>();
        Matcher m = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*").matcher(focus == null ? "" : focus);
        while (m.find()) words.add(m.group());
        List<List<String>> named = new ArrayList<>();
        List<String> others = new ArrayList<>();
        for (List<String> b : blocks) {
            String path = b.get(0).strip();
            String simple = path.substring(path.lastIndexOf('/') + 1).replaceFirst("\\.[A-Za-z]+$", "");
            if (words.contains(simple)) named.add(b);
            else others.add(path);
        }
        StringBuilder out = new StringBuilder();
        for (List<String> b : named) out.append(String.join("\n", b)).append("\n\n");
        String head = out.toString();
        String pathsOnly = others.isEmpty() ? "" : "Other files (paths only -- the project is larger than this prompt "
                + "can outline):\n" + String.join("\n", others) + "\n";
        if (com.walpro.autobuilder.client.PromptTokenBudget.estimateTokens(head + pathsOnly) <= maxTokens) {
            return (head + pathsOnly).stripTrailing();
        }
        return (head + (others.isEmpty() ? "" : "(" + others.size() + " further files of the project are not listed: "
                + "it is larger than this prompt can outline.)")).stripTrailing();
    }

    /** The words the work is about: the subgoal, its criteria and the goal. */
    static String focusText(CycleContextData input) {
        StringBuilder t = new StringBuilder();
        if (input.currentSubGoalDescription() != null) t.append(input.currentSubGoalDescription()).append('\n');
        if (input.currentSubGoalCriteria() != null) input.currentSubGoalCriteria().forEach(c -> t.append(c).append('\n'));
        if (input.currentGoalDescription() != null) t.append(input.currentGoalDescription()).append('\n');
        return t.toString();
    }

    /** Files listed per criterion in {@link #currentImplementationStatusBlock}; the rest are counted. */
    static final int NAME_FILES_SHOWN = 4;

    /** The where-names-occur block for this context, every file counted as changed since adoption. */
    static String currentImplementationStatusBlock(CycleContextData input) {
        return currentImplementationStatusBlock(input, path -> false);
    }

    /**
     * T2-FW: where the names each criterion uses occur in the current files -- a pointer to existing code, stated as
     * what it is: a word search, no check of what the code does. It replaced T2-CC's surface scan, which called every
     * criterion "present" when one of its names occurred anywhere and told the model to answer #NoDiff -- also under a
     * goal whose own text said its check had failed (2026-11-23: packaging failed; criteria that "stayed unmet").
     * Whether a criterion is met comes from the saved results (CRITERIA PROGRESS), never from here.
     *
     * <p>Absent on a goal raised because a check failed (a build-fix or gate work item): there the failure is the
     * evidence. A file of an adopted tree nothing has changed since adoption is marked: its code was there before the
     * work was asked for (T4-FL). Null when no criterion's names occur anywhere.
     */
    static String currentImplementationStatusBlock(CycleContextData input,
            java.util.function.Predicate<String> unchangedSinceAdoption) {
        List<String> criteria = input.currentSubGoalCriteria();
        if (criteria == null || criteria.isEmpty() || raisedByAFailedCheck(input)) return null;
        Map<String, String> files = input.previousOutput();
        if (files == null || files.isEmpty()) return null;

        StringBuilder lines = new StringBuilder();
        boolean anyFound = false;
        for (String criterion : criteria) {
            List<String> names = extractSurfaceScanTerms(criterion).stream().distinct().toList();
            Map<String, Integer> hits = new java.util.LinkedHashMap<>();
            List<String> found = new ArrayList<>();
            for (String name : names) {
                boolean occurs = false;
                for (Map.Entry<String, String> f : files.entrySet()) {
                    if (f.getValue() != null && f.getValue().contains(name)) {
                        hits.merge(f.getKey(), 1, Integer::sum);
                        occurs = true;
                    }
                }
                if (occurs) found.add(name);
            }
            lines.append("• ").append(criterion).append("\n");
            if (found.isEmpty()) {
                lines.append("    none of its names occurs in the files\n");
                continue;
            }
            anyFound = true;
            List<String> ranked = hits.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                    .map(Map.Entry::getKey).toList();
            lines.append("    ").append(found.stream().limit(4).map(n -> "`" + n + "`")
                    .collect(java.util.stream.Collectors.joining(", "))).append(" in: ");
            List<String> shown = new ArrayList<>();
            for (String path : ranked.subList(0, Math.min(NAME_FILES_SHOWN, ranked.size()))) {
                shown.add(unchangedSinceAdoption.test(path) ? path + " (adopted, unchanged)" : path);
            }
            lines.append(String.join(", ", shown));
            if (ranked.size() > NAME_FILES_SHOWN) lines.append(", and ").append(ranked.size() - NAME_FILES_SHOWN).append(" more");
            lines.append("\n");
        }
        if (!anyFound) return null;
        return "--- WHERE THIS WORK'S NAMES ALREADY OCCUR ---\n"
                + "A search of the current files for the names each criterion uses. It shows where existing code is;"
                + " it does not check what that code does.\n"
                + lines.toString().stripTrailing();
    }

    /** A goal raised because a check failed -- a build-fix or gate work item: the failure is its evidence. */
    private static boolean raisedByAFailedCheck(CycleContextData input) {
        String id = input.currentSubGoalId();
        if (id == null || input.remainingGoals() == null) return false;
        return input.remainingGoals().stream().filter(g -> id.equals(g.getId())).anyMatch(g ->
                com.walpro.autobuilder.run.build.BlockerTypes.isBuildFix(g)
                        || com.walpro.autobuilder.run.build.BlockerTypes.isFromGate(g));
    }

    // T3-BO/T3-BQ (2026-07-16): the evolution-side planContextBlock was deleted — see the audit
    // note at the removed call site in getUserPrompt. The evaluation-side equivalent lives in
    // EvaluationProtocolContract (the validated-useful half).

    /** T1-DO: promoted to public so CandidateCoordinator can use it for hasOutputMatchingSubgoal. */
    public static List<String> extractSurfaceScanTerms(String criterion) {
        List<String> terms = new ArrayList<>();
        Matcher m1 = HTTP_PATH_TERM.matcher(criterion);
        while (m1.find()) terms.add(m1.group());
        Matcher m2 = CAMEL_IDENT_TERM.matcher(criterion);
        while (m2.find()) {
            String t = m2.group();
            if (!SURFACE_SCAN_STOP_WORDS.contains(t)) terms.add(t);
        }
        Matcher m3 = PASCAL_IDENT_TERM.matcher(criterion);
        while (m3.find()) {
            String t = m3.group();
            if (!COMMON_CRITERIA_TOKENS.contains(t)) terms.add(t);
        }
        return terms;
    }
}
