package com.walpro.autobuilder.kernel;

import java.util.Objects;
import java.util.Set;

/** Contracts for handing a proposed change from evolution to evaluation and execution. */
public final class ChangeExecution {
    private ChangeExecution() {}

    public record Proposal(String id, String parentAttemptId, String goalId, String fingerprint) {
        public Proposal {
            requireId(id);
        }
    }

    public enum Verdict { ACCEPTED, REJECTED, NOT_EVALUATED }

    public record Evaluation(String proposalId, Verdict verdict, Double score) {
        public Evaluation {
            requireId(proposalId);
            Objects.requireNonNull(verdict);
        }

        public boolean authorizes(Proposal proposal) {
            return verdict == Verdict.ACCEPTED && proposal.id().equals(proposalId);
        }
    }

    public enum Status { APPLIED, SKIPPED, ROLLED_BACK }

    /** Paths touched by this execution, including the paths restored on rollback. */
    public record Result(Status status, Set<String> proposalIds, Set<String> paths) {
        public Result {
            Objects.requireNonNull(status);
            proposalIds = Set.copyOf(proposalIds);
            paths = Set.copyOf(paths);
        }
    }

    private static void requireId(String id) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("A proposal ID is required");
    }
}
