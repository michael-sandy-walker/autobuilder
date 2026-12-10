package com.walpro.autobuilder.analysis.heuristic;

import com.walpro.autobuilder.model.DiffEntry;
import com.walpro.autobuilder.model.DiffReport;
import com.walpro.autobuilder.analysis.diff.DiffService;
import com.walpro.autobuilder.model.DiffType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.run.analysis.HeuristicFinding;
/**
 * T2-FR: the deletion heuristics tell a deleted file from a moved one. Run 2026-12-08_00-23-10 moved
 * {@code domain/Book.java} to {@code domain/model/Book.java}; the "risky-deletion" became an open blocker, then a
 * subgoal of its own. Run 2026-12-07_16-51-43 had its entry-point move vetoed as "Core entry point deletion".
 */
class DeletionVersusMoveTest {

    private static final String OLD_BOOK = "src/main/java/com/example/library/domain/Book.java";
    private static final String NEW_BOOK = "src/main/java/com/example/library/domain/model/Book.java";

    @Test
    void aFileWrittenAgainUnderAnotherPathIsAMoveNotARiskyDeletion() {
        var findings = new ArrayList<HeuristicFinding>();
        new HeuristicScoringEngine().score(new DiffReport(List.of(
                new DiffEntry(DiffType.DELETED, OLD_BOOK, "class Book {}", null, 0, 1),
                new DiffEntry(DiffType.ADDED, NEW_BOOK, null, "class Book {}", 1, 0))), findings);

        assertThat(findings).noneMatch(f -> "risky-deletion".equals(f.type()));
    }

    @Test
    void aFileDeletedWithoutBeingWrittenElsewhereIsStillARiskyDeletion() {
        var findings = new ArrayList<HeuristicFinding>();
        new HeuristicScoringEngine().score(new DiffReport(List.of(
                new DiffEntry(DiffType.DELETED, OLD_BOOK, "class Book {}", null, 0, 1),
                new DiffEntry(DiffType.ADDED, "src/main/java/com/example/library/domain/model/Loan.java", null,
                        "class Loan {}", 1, 0))), findings);

        assertThat(findings).anyMatch(f -> "risky-deletion".equals(f.type()) && OLD_BOOK.equals(f.path()));
    }

    @Test
    void anEntryPointMovedToAnotherPackageIsNotACoreEntryPointDeletion() {
        String oldApp = "src/main/java/com/example/library/domain/LibraryApplication.java";
        String newApp = "src/main/java/com/example/library/LibraryApplication.java";
        var findings = analyze(Map.of(oldApp, "class LibraryApplication {}"),
                Map.of(newApp, "class LibraryApplication {}"), Set.of(oldApp));

        assertThat(findings).noneMatch(f -> "critical-delete".equals(f.type()));
        assertThat(findings).noneMatch(f -> "risky-deletion".equals(f.type()));
    }

    @Test
    void theOnlyEntryPointDeletedIsStillACoreEntryPointDeletion() {
        String oldApp = "src/main/java/com/example/library/domain/LibraryApplication.java";
        var findings = analyze(Map.of(oldApp, "class LibraryApplication {}"), Map.of(), Set.of(oldApp));

        assertThat(findings).anyMatch(f -> "critical-delete".equals(f.type()) && oldApp.equals(f.path()));
    }

    private static List<HeuristicFinding> analyze(Map<String, String> oldFiles, Map<String, String> newFiles,
                                                  Set<String> deleted) {
        var entries = new ArrayList<DiffEntry>();
        for (String d : deleted) entries.add(new DiffEntry(DiffType.DELETED, d, oldFiles.get(d), null, 0, 1));
        for (var e : newFiles.entrySet()) {
            if (!oldFiles.containsKey(e.getKey())) entries.add(new DiffEntry(DiffType.ADDED, e.getKey(), null, e.getValue(), 1, 0));
        }
        DiffService diffService = mock(DiffService.class);
        when(diffService.compareInMemory(anyMap(), anyMap(), any())).thenReturn(new DiffReport(entries));
        return new DefaultMutationHeuristicAnalyzer(diffService).analyze(oldFiles, newFiles, deleted);
    }
}
