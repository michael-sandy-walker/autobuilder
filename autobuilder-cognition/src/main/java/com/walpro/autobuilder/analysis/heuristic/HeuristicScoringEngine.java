package com.walpro.autobuilder.analysis.heuristic;

import com.walpro.autobuilder.model.DiffEntry;
import com.walpro.autobuilder.model.DiffReport;
import com.walpro.autobuilder.model.DiffType;
import com.walpro.autobuilder.run.analysis.HeuristicFinding.Severity;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.walpro.autobuilder.run.analysis.HeuristicFinding;
public class HeuristicScoringEngine {

    public double score(DiffReport diffReport, List<HeuristicFinding> findings) {
        // The scale's origin: no heuristic has said anything yet (HeuristicScoreScale.NEUTRAL).
        double score = HeuristicScoreScale.NEUTRAL;

        List<DiffEntry> entries = diffReport.entries().stream()
                .filter(entry -> !isNoise(entry.path()))
                .collect(Collectors.toList());

        int total = entries.size();

        Map<DiffType, List<DiffEntry>> byType = entries.stream()
                .collect(Collectors.groupingBy(DiffEntry::type));

        int deleted = byType.getOrDefault(DiffType.DELETED, List.of()).size();
        int added = byType.getOrDefault(DiffType.ADDED, List.of()).size();
        int modified = byType.getOrDefault(DiffType.MODIFIED, List.of()).size();

        Set<String> touchedFiles = entries.stream()
                .map(DiffEntry::path)
                .collect(Collectors.toSet());

        // High deletion ratio
        if (total > 0) {
            double deletionRatio = (double) deleted / total;
            if (deletionRatio > 0.5) {
                String description = "More than 50% of changed files were deleted";
                if (!isDuplicateFindingsDescription(findings, description)) {
                    findings.add(new HeuristicFinding(description, Severity.CRITICAL, "deletion-ratio", null));
                    score -= 0.30;
                }
            } else if (deletionRatio > 0.25) {
                String description = "More than 25% of changes were deletions";
                if (!isDuplicateFindingsDescription(findings, description)) {
                    findings.add(new HeuristicFinding(description, Severity.WARNING, "deletion-ratio", null));
                    score -= 0.15;
                }
            }
        }

        // Addition-to-deletion ratio
        if (deleted > 0 && added > deleted * 2) {
            String description = "Many more files added than deleted";
            if (!isDuplicateFindingsDescription(findings, description)) {
                findings.add(new HeuristicFinding(description, Severity.INFO, "add-delete-ratio", null));
                score += 0.03;
            }
        }

        // Penalize risky deletions -- a file the same change writes again under another path was MOVED, not lost
        // (T2-FR: run 2026-12-08_00-23-10 moved Book.java into domain/model/, and the "deletion" became an open
        // blocker the planner turned into a subgoal of its own).
        List<String> written = byType.getOrDefault(DiffType.ADDED, List.of()).stream().map(DiffEntry::path).toList();
        for (DiffEntry entry : byType.getOrDefault(DiffType.DELETED, List.of())) {
            if (Moves.isMoved(entry.path(), written)) continue;
            if (entry.path().endsWith(".java") || entry.path().endsWith(".xml")) {
                findings.add(new HeuristicFinding("Deleted important file: " + entry.path(), Severity.CRITICAL, "risky-deletion", entry.path()));
                score -= 0.10;
            }
        }

        // Reward for minor edits (small, so it doesn't saturate)
        if (deleted == 0 && added == 0 && modified <= 3) {
            String description = "Only a few files modified, no adds/deletes";
            if (!isDuplicateFindingsDescription(findings, description)) {
                findings.add(new HeuristicFinding(description, Severity.INFO, "minor-edits", null));
                score += 0.05;
            }
        }

        // Penalize single-file focus
        if (touchedFiles.size() == 1 && total > 1) {
            String description = "All changes concentrated in a single file";
            if (!isDuplicateFindingsDescription(findings, description)) {
                findings.add(new HeuristicFinding(description, Severity.WARNING, "single-file-focus", touchedFiles.iterator().next()));
                score -= 0.10;
            }
        }

        return clamp01(score);
    }

    private double clamp01(double v) {
        return Math.max(0.0, Math.min(1.0, v));
    }

    private boolean isNoise(String path) {
        if (path == null) return true;
        String lower = path.toLowerCase();
        return lower.endsWith(".reply.txt")
                || lower.contains("/logs/")
                || lower.contains("/responses/")
                || lower.endsWith(".jsonl")
                || path.endsWith(".txt")
                || path.contains("/target/")
                || path.contains("/build/")
                || path.contains(".idea/")
                || path.contains(".git/");
    }
    
    private boolean isDuplicateFindingsDescription(List<HeuristicFinding> findings, String description) {
    	return findings != null && findings.stream().anyMatch(finding -> finding.description().equals(description));
    }
}
