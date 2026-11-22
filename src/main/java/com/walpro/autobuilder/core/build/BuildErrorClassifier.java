package com.walpro.autobuilder.core.build;

import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * T2-CT: classifies a Maven build failure by matching well-known error patterns in stderr.
 * Returns a {@link Classification} carrying the error kind and concrete acceptance criteria
 * that name the actual missing artifact, so the evolver has an unambiguous repair target.
 */
public final class BuildErrorClassifier {

    public enum Kind {
        MISSING_POM,
        DEPENDENCY_NOT_RESOLVABLE,
        CANNOT_FIND_SYMBOL,
        PACKAGE_DOES_NOT_EXIST,
        /**
         * T2-FF: a generic call's type parameter is fixed by one part of a statement and contradicted by another
         * ("inference variable T has incompatible bounds"). Before 2026-11-22 it fell to UNKNOWN, so no deterministic
         * fix could ever run on it -- half of all probe failures over 111 runs carried it.
         */
        INFERENCE_CONFLICT,
        UNKNOWN
    }

    /**
     * T4-AN-4 / T4-AN-7: technology-agnostic partition of build errors. Populated by the
     * adaptive {@link BuildErrorClassifierAgent} when enabled; otherwise derived from
     * {@link Kind} by the pattern fallback. The category — not {@code Kind} — is the
     * structural commitment future build-fix consumers (T4-AN-6 inner loop, T1-DT gate)
     * branch on.
     */
    public enum Category { CONFIG_FIXABLE, SOURCE_FIXABLE, MIXED, UNKNOWN }

    /**
     * T4-AN-4: extended classification carrier. {@code kind} stays load-bearing for the
     * existing deterministic resolver chain (T4-AX/AY/AZ); the new fields are populated by
     * the adaptive classifier when enabled and consumed by prompt blocks + future inner-loop
     * exit conditions. All new fields are nullable; pattern-fallback {@link #classify} leaves
     * them null and only sets {@code category} from {@link #defaultCategoryFor(Kind)}.
     */
    public record Classification(
            Kind kind,
            List<String> criteria,
            Category category,
            String summaryLine,
            String missingArtifact,
            String missingSymbol,
            String suggestedFix
    ) {
        public Classification(Kind kind, List<String> criteria) {
            this(kind, criteria, defaultCategoryFor(kind), null, null, null, null);
        }
    }

    public static Category defaultCategoryFor(Kind kind) {
        return switch (kind) {
            case MISSING_POM, PACKAGE_DOES_NOT_EXIST, DEPENDENCY_NOT_RESOLVABLE -> Category.CONFIG_FIXABLE;
            case CANNOT_FIND_SYMBOL, INFERENCE_CONFLICT -> Category.SOURCE_FIXABLE;
            case UNKNOWN -> Category.UNKNOWN;
        };
    }

    public static final Pattern ANSI_ESCAPE = Pattern.compile("\u001B\\[[0-9;]*m");

    private static final Pattern MISSING_POM_PATTERN =
            Pattern.compile("no POM in this directory|could not find a POM", Pattern.CASE_INSENSITIVE);

    private static final Pattern CANNOT_FIND_SYMBOL_PATTERN =
            Pattern.compile("symbol:\\s*(?:class|variable|method)\\s+(\\S+)", Pattern.CASE_INSENSITIVE);

    // Maven reports an unresolvable dependency in TWO wordings, and both occur in the same run.
    // The singular names one coordinate; the list names every failing coordinate on one line, and
    // it is the MORE common of the two. Measured on run 2026-08-28_03-51-21: 29 singular against
    // 31 list lines, one of which carried sixteen coordinates. Matching only the singular reads a
    // fraction of the failure and would repair one artifact per build attempt while the rest stay
    // broken — the same shape of mistake as reading only one of javac's two `location:` forms.
    private static final Pattern DEPENDENCY_NOT_RESOLVABLE_PATTERN = Pattern.compile(
            "Could not (?:find|resolve) artifact\\s+([\\w.\\-]+:[\\w.\\-]+:[\\w.\\-]+:[^\\s]+)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern DEPENDENCY_LIST_PATTERN = Pattern.compile(
            "(?:The following artifacts could not be resolved|Could not resolve dependencies for project)"
                    + "[^\\n]*", Pattern.CASE_INSENSITIVE);

    // groupId:artifactId:type[:classifier]:version, as Maven prints coordinates. Segment content
    // is restricted so neighbouring prose, URLs and timestamps cannot be mistaken for a coordinate.
    private static final Pattern COORDINATE = Pattern.compile(
            "\\b([\\w.\\-]+:[\\w.\\-]+:[\\w.\\-]+(?::[\\w.\\-]+)?:[\\w.\\-]+)");

    private static final Pattern PACKAGE_DOES_NOT_EXIST_PATTERN =
            Pattern.compile("package\\s+(\\S+)\\s+does not exist", Pattern.CASE_INSENSITIVE);

    private BuildErrorClassifier() {}

    public static Classification classify(String stderr) {
        if (stderr == null || stderr.isBlank()) {
            return unknown();
        }
        String plain = ANSI_ESCAPE.matcher(stderr).replaceAll("");

        if (MISSING_POM_PATTERN.matcher(plain).find()) {
            return new Classification(Kind.MISSING_POM, List.of(
                    "A pom.xml file exists at the project root",
                    "mvn compile exits 0 with no errors"
            ));
        }

        // CAUSE BEFORE CASCADE. An unresolvable import emits BOTH markers for the same file:
        // "package p does not exist" on the import line, then "cannot find symbol: class T" on
        // every use of a type from p. Testing the symbol first returned the CASCADE, so the
        // criterion became "the missing symbol 'JpaRepository' is defined or imported correctly"
        // — pointing the loop at creating or importing a type that no import can reach, because
        // the package is absent from the classpath. Measured on run 2026-08-24_00-07-06: the
        // package marker was present in every failing build and PACKAGE_DOES_NOT_EXIST was
        // classified ZERO times, while the loop spent 20 cycles editing the file and halted on a
        // convergence stall. A missing package almost always produces cascade symbol errors, so
        // the symptom masked the cause essentially whenever the cause occurred.
        //
        // The two kinds route differently and that is the point: PACKAGE_DOES_NOT_EXIST is
        // CONFIG_FIXABLE (the classpath/dependency path), CANNOT_FIND_SYMBOL is SOURCE_FIXABLE.
        // Stderr carrying only symbol errors is unaffected — this reorder only decides which wins
        // when both are present, and when both are present the package is the one to fix.
        // CAUSE BEFORE CASCADE, one stage earlier than the package/symbol split below. A
        // dependency that will not resolve fails the build before compilation, and every package
        // and symbol error in the same output is downstream of it. Measured on run
        // 2026-08-28_03-51-21: 29 resolution failures across six invented coordinates, the same
        // one re-proposed nine times running, while the loop steered on compile-stage errors it
        // had not reached — because this shape matched no pattern and classified UNKNOWN, which
        // returns the injector at its first gate.
        List<String> unresolvable = unresolvableCoordinates(plain);
        if (!unresolvable.isEmpty()) {
            String coordinate = unresolvable.get(0);
            String subject = unresolvable.size() == 1
                    ? "The declared dependency '" + coordinate + "'"
                    : "Every declared dependency named in the failure, including '" + coordinate + "',";
            return new Classification(Kind.DEPENDENCY_NOT_RESOLVABLE, List.of(
                    subject + " resolves from the configured repositories",
                    "mvn compile exits 0 with no errors"
            ));
        }

        Matcher packageMatcher = PACKAGE_DOES_NOT_EXIST_PATTERN.matcher(plain);
        if (packageMatcher.find()) {
            String pkg = packageMatcher.group(1);
            return new Classification(Kind.PACKAGE_DOES_NOT_EXIST, List.of(
                    "The missing package '" + pkg + "' is available on the compile classpath",
                    "mvn compile exits 0 with no errors"
            ));
        }

        Matcher symbolMatcher = CANNOT_FIND_SYMBOL_PATTERN.matcher(plain);
        if (symbolMatcher.find()) {
            String symbol = symbolMatcher.group(1);
            return new Classification(Kind.CANNOT_FIND_SYMBOL, List.of(
                    "The missing symbol '" + symbol + "' is defined or imported correctly",
                    "mvn compile exits 0 with no errors"
            ));
        }

        // T2-FF: after the symbol and package kinds -- a missing type is the cause, a conflict it produces the cascade.
        if (INFERENCE_CONFLICT_PATTERN.matcher(plain).find()) {
            return new Classification(Kind.INFERENCE_CONFLICT, List.of(
                    "Every generic call's type is consistent across the statement it is in",
                    "mvn compile exits 0 with no errors"
            ));
        }

        return unknown();
    }

    /** T2-FF: javac's wording of a generic call whose type parameter one part fixes and another contradicts. */
    public static final Pattern INFERENCE_CONFLICT_PATTERN = Pattern.compile(
            "incompatible types: inference variable \\w+ has incompatible bounds");

    private static Classification unknown() {
        return new Classification(Kind.UNKNOWN, List.of(
                "Project compiles without errors (mvn build exits 0)",
                "Compile error reported in the previous build is resolved"
        ));
    }

    /**
     * Extracts the offending token from stderr for kinds that name one (coordinate, package or
     * symbol).
     * Returns empty for {@link Kind#MISSING_POM} and {@link Kind#UNKNOWN} since they carry no token.
     * Used by deterministic fix resolvers to decide which dependency to add.
     */
    public static Optional<String> extractToken(String stderr, Kind kind) {
        if (stderr == null || stderr.isBlank() || kind == null) return Optional.empty();
        String plain = ANSI_ESCAPE.matcher(stderr).replaceAll("");
        return switch (kind) {
            case DEPENDENCY_NOT_RESOLVABLE -> unresolvableCoordinates(plain).stream().findFirst();
            case PACKAGE_DOES_NOT_EXIST -> firstMatch(PACKAGE_DOES_NOT_EXIST_PATTERN, plain);
            case CANNOT_FIND_SYMBOL -> firstMatch(CANNOT_FIND_SYMBOL_PATTERN, plain);
            case MISSING_POM, INFERENCE_CONFLICT, UNKNOWN -> Optional.empty();
        };
    }

    /**
     * T4-DH: every distinct coordinate the build could not resolve, in order of first appearance.
     * One build reports the same coordinate many times and {@link #extractToken} names only the
     * first, so the resolver reads the whole set rather than repairing one per attempt.
     */
    public static List<String> unresolvableCoordinates(String stderr) {
        if (stderr == null || stderr.isBlank()) return List.of();
        String plain = ANSI_ESCAPE.matcher(stderr).replaceAll("");
        java.util.LinkedHashSet<String> found = new java.util.LinkedHashSet<>();
        Matcher singular = DEPENDENCY_NOT_RESOLVABLE_PATTERN.matcher(plain);
        while (singular.find()) found.add(singular.group(1));
        // The list wording carries every failing coordinate on one line; scan only that line so
        // prose elsewhere in the build output cannot contribute a false coordinate.
        Matcher list = DEPENDENCY_LIST_PATTERN.matcher(plain);
        while (list.find()) {
            String line = list.group();
            // The line opens by naming the PROJECT being built —
            // `Could not resolve dependencies for project com.x:x:jar:0.0.1-SNAPSHOT: The following
            // artifacts could not be resolved: …` — so scanning the whole line would offer the
            // project's own coordinate as something to delete from its own pom. Only what follows
            // the list marker is a failing dependency.
            int marker = line.toLowerCase().indexOf("could not be resolved:");
            if (marker < 0) continue;
            Matcher coordinate = COORDINATE.matcher(line.substring(marker));
            while (coordinate.find()) found.add(coordinate.group(1));
        }
        return List.copyOf(found);
    }

    private static Optional<String> firstMatch(Pattern p, String text) {
        Matcher m = p.matcher(text);
        return m.find() ? Optional.of(m.group(1)) : Optional.empty();
    }
}
