package com.walpro.autobuilder.core.coldread;

import com.walpro.autobuilder.build.CriterionExercises;
import com.walpro.autobuilder.core.coldread.ClaimProposer.Claim;
import com.walpro.autobuilder.core.coldread.ReverseEngineeringService.Account;
import com.walpro.autobuilder.core.coldread.ReverseEngineeringService.Feature;
import com.walpro.autobuilder.core.coldread.ReverseEngineeringService.JudgedClaim;
import com.walpro.autobuilder.core.coldread.entry.EntryKind;
import com.walpro.autobuilder.core.coldread.entry.LibraryStyleAdapter;
import com.walpro.autobuilder.core.merge.ProjectMerge;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * T4-EK slice (b): an account, and the seed the operator confirmed from it, made into a project the loop can carry on:
 * ledger entry 1, a root goal, one COMPLETED goal per feature carrying the criteria that earned it, and an ACTIVE
 * requirement for every line the operator added that no claim supports.
 *
 * <p>The root stays open: the loop closes it through its own closure edge, which exercises the criteria -- each one by
 * the exercise that earned it ({@link CriterionExercises}; a library's claims as tests in the project's own suite). A
 * project the loop did not build is thereby checked by the loop exactly as one it built, and reaches GOAL_FULFILLED
 * only if the tree still bears out what was found.
 */
@Slf4j
@Service
public class ReverseEngineeringConfirmation {

    static final String TEST_PREFIX = "Earned";

    private final com.walpro.autobuilder.goal.GoalTree goalTree;
    private final com.walpro.autobuilder.goal.GoalCommands goalCommands;
    private final com.walpro.autobuilder.goal.GoalProgression goalProgression;
    private final CriterionExercises exercises;
    private final LibraryStyleAdapter library;
    private final com.walpro.autobuilder.build.ClaimTests claimTests;
    private final Path base;

    public ReverseEngineeringConfirmation(com.walpro.autobuilder.goal.GoalTree goalTree, com.walpro.autobuilder.goal.GoalCommands goalCommands,
                                          com.walpro.autobuilder.goal.GoalProgression goalProgression, CriterionExercises exercises, LibraryStyleAdapter library,
                                          @Value("${file.base-path}") String fileBasePath) {
        this(goalTree, goalCommands, goalProgression, exercises, library, new com.walpro.autobuilder.build.ClaimTests(fileBasePath), fileBasePath);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ReverseEngineeringConfirmation(com.walpro.autobuilder.goal.GoalTree goalTree, com.walpro.autobuilder.goal.GoalCommands goalCommands,
                                          com.walpro.autobuilder.goal.GoalProgression goalProgression, CriterionExercises exercises, LibraryStyleAdapter library,
                                          com.walpro.autobuilder.build.ClaimTests claimTests,
                                          @Value("${file.base-path}") String fileBasePath) {
        this.claimTests = claimTests;
        this.goalTree = goalTree;
        this.goalCommands = goalCommands;
        this.goalProgression = goalProgression;
        this.exercises = exercises;
        this.library = library;
        this.base = Path.of(fileBasePath);
    }

    /** What confirming made: the root, the earned goals in order, the operator's open requirements. */
    public record Made(String root, List<String> earned, List<String> open, int criteria) {
    }

    public Made confirm(Account account, String confirmed) throws IOException {
        return confirm(account, confirmed, List.of());
    }

    /** The lines of a confirmed seed that rest on no kept claim -- the operator's own, to be checked before they are work. */
    public static List<String> stated(Account account, String confirmed) {
        Set<String> featureNames = new LinkedHashSet<>();
        account.features().forEach(f -> featureNames.add(f.name()));
        return SeedComposer.lines(confirmed, featureNames).stream().filter(l -> l.kind().equals(SeedComposer.Line.UNCITED))
                .map(SeedComposer.Line::text).distinct().toList();
    }

    /**
     * @param checked T4-EK slice (c): what checking the operator's own lines against the code found
     *                ({@link ReverseEngineeringService#checkStated}). A line the project was shown to do already becomes
     *                a COMPLETED goal with the criteria that showed it, like a feature's; any other line is open work.
     */
    public Made confirm(Account account, String confirmed, List<ReverseEngineeringService.StatedLine> checked) throws IOException {
        if (goalTree.getRootGoal() != null) {
            throw new IllegalStateException("this run already has a root goal; a project's first purpose is set once");
        }
        Set<String> featureNames = new LinkedHashSet<>();
        account.features().forEach(f -> featureNames.add(f.name()));
        List<SeedComposer.Line> lines = SeedComposer.lines(confirmed, featureNames);
        Set<String> kept = SeedComposer.keptIds(account);
        for (SeedComposer.Line l : lines) {
            List<String> unknown = l.cites().stream().filter(c -> !kept.contains(c)).toList();
            if (!unknown.isEmpty()) {
                throw new IllegalArgumentException("\"" + l.text() + "\" cites " + String.join(", ", unknown)
                        + ", which is not a kept claim");
            }
        }
        if (lines.stream().noneMatch(l -> l.kind().equals(SeedComposer.Line.CITED))) {
            throw new IllegalArgumentException("the seed has no line resting on a kept claim");
        }

        Map<String, List<Claim>> criteriaByFeature = criteria(account);
        List<CriterionExercises.Stored> stored = new ArrayList<>();
        Map<Claim, String> textOf = new LinkedHashMap<>();
        Set<String> used = new LinkedHashSet<>();
        for (List<Claim> claims : criteriaByFeature.values()) {
            for (Claim k : claims) {
                // The text keys the stored exercise, so two claims worded alike must not share it.
                String text = used.add(k.text()) ? k.text() : k.text() + " (" + k.id() + ")";
                used.add(text);
                textOf.put(k, text);
                if (k.kind() == EntryKind.SERVICE_STYLE) {
                    stored.add(new CriterionExercises.Stored(text, k.kind().label(), k.sequence(), k.expected(),
                            Map.of(), List.of(), null));
                } else if (k.kind() == EntryKind.COMMAND_STYLE) {
                    stored.add(new CriterionExercises.Stored(text, k.kind().label(), List.of(), k.expected(),
                            k.run().files(), k.run().args(), k.run().outputContains()));
                }
            }
        }
        Map<String, List<Claim>> shownByLine = new LinkedHashMap<>();
        for (ReverseEngineeringService.StatedLine c : checked) {
            if (!c.holds()) continue;
            List<Claim> shown = new ArrayList<>();
            for (Claim k : c.claims()) {
                String text = used.add(k.text()) ? k.text() : k.text() + " (" + k.id() + ")";
                used.add(text);
                textOf.put(k, text);
                shown.add(k);
                if (k.kind() == EntryKind.SERVICE_STYLE) {
                    stored.add(new CriterionExercises.Stored(text, k.kind().label(), k.sequence(), k.expected(),
                            Map.of(), List.of(), null));
                } else if (k.kind() == EntryKind.COMMAND_STYLE) {
                    stored.add(new CriterionExercises.Stored(text, k.kind().label(), List.of(), k.expected(),
                            k.run().files(), k.run().args(), k.run().outputContains()));
                }
            }
            shownByLine.put(c.line(), shown);
        }
        // Written before any goal: completing a goal may already exercise its criteria.
        exercises.write(stored);
        Map<String, List<Claim>> tests = new LinkedHashMap<>(criteriaByFeature);
        shownByLine.forEach((line, shown) -> tests.put("stated: " + line, shown));
        writeClaimTests(tests);

        String seed = seedText(lines);
        Files.createDirectories(base.resolve("bootstrap"));
        Files.writeString(base.resolve("bootstrap/seed.txt"), seed);
        String root = "goal-" + UUID.randomUUID();
        goalCommands.addInitialGoal(root, seed, com.walpro.autobuilder.run.goal.InputEntry.BY_REVERSE_ENGINEERING);

        writeRules(seed, lines.stream().filter(l -> l.kind().equals(SeedComposer.Line.RULE))
                .map(SeedComposer.Line::text).distinct().toList());

        List<String> earned = new ArrayList<>();
        int criteria = 0;
        for (Feature f : SeedComposer.ordered(account.features())) {
            List<Claim> claims = criteriaByFeature.getOrDefault(f.name(), List.of());
            if (claims.isEmpty()) continue;
            List<String> featureLines = lines.stream()
                    .filter(l -> l.kind().equals(SeedComposer.Line.CITED) && f.name().equals(featureOf(l, account)))
                    .map(SeedComposer.Line::text).toList();
            String description = f.name() + " -- " + (featureLines.isEmpty() ? String.join(", ", f.entryPoints())
                    : String.join("; ", featureLines));
            String id = "goal-" + UUID.randomUUID();
            goalProgression.addEarnedGoal(id, description, root, claims.stream().map(textOf::get).toList(),
                    "reverse-engineered: " + claims.size() + " criteria held on the tree as it was imported and stopped "
                            + "holding with " + f.name() + "'s ways in taken out");
            earned.add(id);
            criteria += claims.size();
        }
        List<String> open = new ArrayList<>();
        for (SeedComposer.Line l : lines) {
            if (!l.kind().equals(SeedComposer.Line.UNCITED)) continue;
            String id = "goal-" + UUID.randomUUID();
            List<Claim> shown = shownByLine.remove(l.text());
            if (shown != null) {
                // The operator's line, already true of the code: earned like a feature, not planned as work.
                goalProgression.addEarnedGoal(id, l.text(), root, shown.stream().map(textOf::get).toList(),
                        "stated by the operator and found to hold already: " + shown.size() + " criteria held on the tree "
                                + "as it was imported and stopped holding with their way in taken out");
                earned.add(id);
                criteria += shown.size();
                continue;
            }
            goalCommands.addSubGoal(id, l.text(), false, root, "operator", null);
            open.add(id);
        }
        log.warn("T4-EK: confirmed -- root {}, {} earned goal(s) with {} criteria, {} open requirement(s) from the operator",
                root, earned.size(), criteria, open.size());
        return new Made(root, earned, open, criteria);
    }

    /**
     * The kept claims by feature, without repeats: two claims with the same exercise are one criterion (the values the
     * proposer made unique to each claim -- {@code 100000n} -- do not make them different).
     */
    static Map<String, List<Claim>> criteria(Account account) {
        Map<String, List<Claim>> out = new LinkedHashMap<>();
        Set<String> seen = new LinkedHashSet<>();
        for (JudgedClaim j : account.claims()) {
            if (j.byFeature() == null || !"anchored".equals(j.byFeature().verdict())) continue;
            Claim k = j.claim();
            // T4-EO: kept as it went out on the tree as it is -- with the pages that were fetched for its forms named,
            // so the loop's own check sends what the claim was observed with.
            List<com.walpro.autobuilder.build.CriterionProbeSynthesizer.ProbeRequest> sent = j.observations().stream()
                    .filter(o -> "as-is".equals(o.variant()) && o.sent() != null).map(ReverseEngineeringService.Observation::sent).findFirst().orElse(null);
            if (sent != null && k.kind() == EntryKind.SERVICE_STYLE) {
                k = new Claim(k.id(), k.capability(), k.text(), k.kind(), sent, k.expected(), k.test(), k.run());
            }
            if (!seen.add(signature(k))) continue;
            out.computeIfAbsent(j.byFeature().feature(), f -> new ArrayList<>()).add(k);
        }
        return out;
    }

    static String signature(Claim k) {
        String exercise = switch (k.kind()) {
            case SERVICE_STYLE -> k.sequence() + " -> " + k.expected();
            case COMMAND_STYLE -> k.run().files() + " " + k.run().args() + " -> " + k.expected() + " " + k.run().outputContains();
            case LIBRARY_STYLE -> k.test();
        };
        return k.kind() + ":" + exercise.replaceAll("100\\d{4}", "#");
    }

    /** The seed as it is kept: the confirmed text without the claim ids (they live with the goals' criteria). */
    /** What landing a later input's lines made: the goals of the lines the project already does, and of the others. */
    public record Landed(List<String> held, List<String> open, int criteria) {
    }

    /**
     * T4-ES: the lines of a LATER input, stated in words about a project that has a root, land in its goal tree after
     * they were checked against the code ({@link ReverseEngineeringService#checkStated}): a line the project already
     * does becomes a COMPLETED goal carrying the checks that showed it (their exercises stored, a library's as claim
     * tests, exactly as a reverse-engineered feature's), and nothing is built for it; every other line becomes an open
     * goal under the root, which is reopened for it. With no line open the project stays as finished as it was.
     */
    public Landed landStated(String inputId, List<ReverseEngineeringService.StatedLine> checked) throws IOException {
        var root = goalTree.getRootGoal();
        if (root == null) throw new IllegalStateException("this project has no goal yet; a first goal is set, not added");
        List<CriterionExercises.Stored> stored = new ArrayList<>();
        Map<String, List<Claim>> tests = new LinkedHashMap<>();
        Map<Claim, String> textOf = new LinkedHashMap<>();
        for (ReverseEngineeringService.StatedLine c : checked) {
            for (Claim k : c.claims()) {
                // The text keys the stored exercise: a wording already stored for another check is told apart by its id.
                String text = exercises.of(k.text()).isEmpty() && !textOf.containsValue(k.text()) ? k.text()
                        : k.text() + " (" + k.id() + ")";
                textOf.put(k, text);
                if (k.kind() == EntryKind.SERVICE_STYLE) {
                    stored.add(new CriterionExercises.Stored(text, k.kind().label(), k.sequence(), k.expected(),
                            Map.of(), List.of(), null));
                } else if (k.kind() == EntryKind.COMMAND_STYLE) {
                    stored.add(new CriterionExercises.Stored(text, k.kind().label(), List.of(), k.expected(),
                            k.run().files(), k.run().args(), k.run().outputContains()));
                }
            }
            if (c.holds()) tests.put("stated: " + c.line(), c.claims());
        }
        exercises.append(stored);
        writeClaimTests(tests);
        List<String> held = new ArrayList<>(), open = new ArrayList<>();
        int criteria = 0;
        for (ReverseEngineeringService.StatedLine c : checked) {
            if (c.holds()) {
                String id = "goal-" + UUID.randomUUID();
                goalProgression.addEarnedGoal(id, c.line(), root.getId(), c.claims().stream().map(textOf::get).toList(),
                        "stated later and found to hold already: " + c.claims().size() + " criteria held on the project's "
                                + "code as it was and stopped holding with their way in taken out");
                goalCommands.updatePlanning(id, planning -> planning.withInputId(inputId));
                held.add(id);
                criteria += c.claims().size();
            } else {
                open.add(goalCommands.landIntent(inputId, c.line(), List.of()));
            }
        }
        log.warn("T4-ES: input {} landed -- {} line(s) the project already does ({} criteria), {} open", inputId, held.size(),
                criteria, open.size());
        return new Landed(held, open, criteria);
    }

    /**
     * T4-EK slice (c): the rules the operator confirmed join the project's obligations as {@code rule:} lines -- beside
     * whatever the file already holds for this seed (written when the root was set), each once. They guide the work
     * and never block completion; the seed itself does not carry them.
     */
    private void writeRules(String seed, List<String> rules) throws IOException {
        if (rules.isEmpty()) return;
        Path file = base.resolve(com.walpro.autobuilder.run.goal.SeedObligationsFile.PATH);
        List<String> lines = new ArrayList<>();
        if (Files.isRegularFile(file)) {
            var parsed = com.walpro.autobuilder.run.goal.SeedObligationsFile.read(Files.readString(file), seed);
            if (parsed.usable()) lines.addAll(parsed.obligations());
        }
        for (String r : rules) {
            String line = com.walpro.autobuilder.run.goal.SeedRequirements.RULE_MARKER + " " + r;
            if (lines.stream().noneMatch(l -> l.equalsIgnoreCase(line))) lines.add(line);
        }
        Files.createDirectories(file.getParent());
        Files.writeString(file, com.walpro.autobuilder.run.goal.SeedObligationsFile.render(seed, lines));
        log.warn("T4-EK: {} rule(s) on how work on this project is done written to {}", rules.size(), file);
    }

    /**
     * The feature a cited line belongs to: the one it stands under, or -- T4-EQ, under a heading that names a use
     * and no feature -- the feature of the first claim it cites.
     */
    static String featureOf(SeedComposer.Line l, Account account) {
        if (l.feature() != null) return l.feature();
        for (String id : l.cites()) {
            for (JudgedClaim j : account.claims()) {
                if (j.claim().id().equals(id) && j.byFeature() != null && j.byFeature().feature() != null) {
                    return j.byFeature().feature();
                }
            }
        }
        return null;
    }

    static String seedText(List<SeedComposer.Line> lines) {
        StringBuilder sb = new StringBuilder();
        for (SeedComposer.Line l : lines) {
            switch (l.kind()) {
                case SeedComposer.Line.RULE -> { }   // how the work is done: the obligations file's, not the seed's
                case SeedComposer.Line.HEADER, SeedComposer.Line.SECTION -> sb.append('\n').append(l.text()).append(":\n");
                case SeedComposer.Line.CONTEXT -> sb.append(SeedRefiner.CONTEXT).append(' ').append(l.text()).append('\n');
                case SeedComposer.Line.DECLARED -> sb.append(SeedRefiner.DECLARED).append(' ').append(l.text()).append('\n');
                case SeedComposer.Line.SUMMARY -> sb.append(SeedRefiner.SUMMARY).append(' ').append(l.text()).append('\n');
                case SeedComposer.Line.CASE -> sb.append("  - ").append(l.text()).append('\n');
                case SeedComposer.Line.QUOTE -> sb.append(l.text()).append('\n');
                case SeedComposer.Line.PURPOSE -> sb.append("What it is: ").append(l.text()).append('\n');
                default -> sb.append("- ").append(l.text()).append('\n');
            }
        }
        return sb.toString().strip() + "\n";
    }

    /**
     * A library's claims are tests. They are kept beside the criteria ({@link ClaimTests}, {@code meta/claim-tests/}),
     * not in the project's code: the test gate puts them into the tree for each run of the suite and takes them out
     * again.
     */
    private void writeClaimTests(Map<String, List<Claim>> criteriaByFeature) throws IOException {
        List<Claim> tests = criteriaByFeature.values().stream().flatMap(List::stream)
                .filter(k -> k.kind() == EntryKind.LIBRARY_STYLE).toList();
        if (tests.isEmpty()) return;
        var sources = ProjectMerge.files(base.resolve("output"));
        String pkg = LibraryStyleAdapter.homePackage(library.find(sources, null));
        String imports = LibraryStyleAdapter.imports(sources, pkg);
        for (Claim k : tests) {
            String cls = TEST_PREFIX + Character.toUpperCase(k.id().charAt(0)) + k.id().substring(1) + "Test";
            claimTests.write((pkg.isEmpty() ? "" : pkg.replace('.', '/') + "/") + cls + ".java",
                    library.source(pkg, imports, cls, k.test()));
        }
    }
}
