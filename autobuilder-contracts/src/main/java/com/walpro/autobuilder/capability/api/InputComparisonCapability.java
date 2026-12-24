package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.contract.ContractId;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;

import java.util.List;

/**
 * Compares what is brought into a project with what the project has: where the two differ, what a decision between them
 * rules out, and how a conflict can be resolved. It advises: what is raised, held or retired is the host's, and the
 * person decides. The two sides are the receiving project and the brought one.
 */
public interface InputComparisonCapability
        extends Capability<InputComparisonCapability.Request, InputComparisonCapability.Answer> {

    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("92641b46-79d4-4318-a305-06ffb10053bd"), new ContractVersion("1")),
            new ContractReference(ContractId.of("b22fae1c-ad8d-45f1-bd0c-1a76910dd38a"), new ContractVersion("1")));

    /** A question; each says which answer belongs to it. Any may be answered {@link Unusable}. */
    sealed interface Request {}

    /** Which of the receiving project's {@code types} deal with the same concept or rule as a brought type's {@code source}? {@link Names}. */
    record SameConcept(String specification, List<String> types, String source) implements Request {
        public SameConcept {
            types = List.copyOf(types);
        }
    }

    /** On which rules would the two pieces of code give a different result for the same input? {@link Differences}. */
    record Differing(String specification, String receiving, String brought) implements Request {}

    /** Which of the brought project's {@code types} does the intent require to be used, not written again? {@link Names}. */
    record TypesToUse(String project, String intent, List<String> types) implements Request {
        public TypesToUse {
            types = List.copyOf(types);
        }
    }

    /** Does the intent name this difference, deciding it for the brought project? {@link Decided}. */
    record SettledByIntent(String intent, Difference difference) implements Request {}

    /** Is it impossible for a requirement the brought project met on its own to be true of the merged one? {@link Decided}. */
    record Impossible(String specification, String intent, String requirement) implements Request {}

    /** Which of the receiving project's requirements state its rule in this difference? {@link Lines}. */
    record Stating(List<String> requirements, Difference difference) implements Request {
        public Stating {
            requirements = List.copyOf(requirements);
        }
    }

    /** Which of one side's requirements cannot hold together with what was decided on {@code subject}? {@link Lines}. */
    record RuledOut(Side side, List<String> requirements, String subject, String decided) implements Request {
        public RuledOut {
            requirements = List.copyOf(requirements);
        }
    }

    /** Which pairs of these decisions might not hold together? {@link Pairs}. */
    record PairsToAsk(String specification, List<String> decisions) implements Request {
        public PairsToAsk {
            decisions = List.copyOf(decisions);
        }
    }

    /** Can the merged project satisfy both decisions? {@link Together}. */
    record BothHold(String specification, String first, String second) implements Request {}

    /**
     * In which ways can the conflict be resolved? {@link Options}.
     *
     * @param kind  what the conflict is about, in words
     * @param aFile whether it is a file both have; each option then says whose the merged file starts from
     */
    record Resolving(String specification, String intent, String kind, String subject, String receiving, String brought,
                     boolean aFile) implements Request {}

    enum Side { RECEIVING, BROUGHT }

    /** One rule the two sides have differently. */
    record Difference(String what, String receiving, String brought) {}

    sealed interface Answer {}

    /** Names from the lists the question gave; empty when none fits. */
    record Names(List<String> names) implements Answer {
        public Names {
            names = List.copyOf(names);
        }
    }

    /** Empty when there is none. */
    record Differences(List<Difference> differences) implements Answer {
        public Differences {
            differences = List.copyOf(differences);
        }
    }

    record Decided(boolean yes) implements Answer {}

    /** The requirements by their place in the question's list, the first counted as 1; empty when none. */
    record Lines(List<Integer> numbers) implements Answer {
        public Lines {
            numbers = List.copyOf(numbers);
        }
    }

    /** Empty when every two hold together. */
    record Pairs(List<Pair> pairs) implements Answer {
        public Pairs {
            pairs = List.copyOf(pairs);
        }
    }

    /** Two decisions by their place in the question's list, the first counted as 1. */
    record Pair(int first, int second) {}

    /** @param reason why, and for a {@link Holding#TENSION} the way in which both can hold */
    record Together(Holding holding, String reason) implements Answer {}

    enum Holding {
        /** Following one makes the other impossible. */
        CONTRADICTS,
        /** Both can hold, but only in a particular way their words do not say. */
        TENSION,
        TOGETHER
    }

    /** @param options two or more ways, at most one of them recommended */
    record Options(List<Option> options) implements Answer {
        public Options {
            options = List.copyOf(options);
        }
    }

    /**
     * @param resolution the rule or instruction the merged project would follow
     * @param effect     what choosing it changes
     * @param why        why it is recommended; null when it is not, or no reason is given
     * @param base       whose file the merged file starts from; null for neither, or when it is not about a file
     */
    record Option(String resolution, String effect, boolean recommended, String why, Side base) {}

    /** No answer that can be used, and why; it settles nothing. */
    record Unusable(String reason, String transcript) implements Answer {}
}
