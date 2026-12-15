package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.contract.ContractId;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;

import java.util.List;

/**
 * A planner splits the work under one goal into subgoals, from what the loop observed. It proposes; the host decides
 * what is adopted, pruned or reactivated, so nothing a planner answers changes the goal tree by itself.
 */
public interface PlanningCapability extends Capability<PlanningCapability.Request, PlanningCapability.Answer> {

    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("0b8f0c7e-5d47-4c1e-9a43-6f2a1d9e8b51"), new ContractVersion("1")),
            new ContractReference(ContractId.of("c4e2a9d1-7b36-4f80-8e15-2d9b7a6c3f04"), new ContractVersion("1")));

    /**
     * @param goal     the specification the whole project works toward
     * @param scope    the goal the plan is for: the current subgoal, or the one new work goes under; null when none
     * @param evidence what the loop observed, as named sections of text in the order a reader should take them
     * @param cycle    the loop cycle this request belongs to, as the run's logs name it
     */
    record Request(String goal, String scope, List<Section> evidence, String cycle) {
        public Request {
            evidence = List.copyOf(evidence);
        }
    }

    /** One named part of what the loop observed. */
    record Section(String name, String text) {}

    /** A proposed subgoal and the criteria that say it is done. */
    record ProposedGoal(String description, List<String> criteria) {
        public ProposedGoal {
            criteria = List.copyOf(criteria);
        }
    }

    sealed interface Answer {
        /** The provider's own words, when it has any; a model's reply as it came. */
        String transcript();
    }

    /**
     * Changes to the plan: subgoals to add, in order; goals (by id or description, as the evidence named them) to
     * remove; given-up goals (by id) to reactivate.
     */
    record Plan(List<ProposedGoal> goals, List<String> removals, List<String> reactivations, String rationale,
                String message, String transcript) implements Answer {
        public Plan {
            goals = List.copyOf(goals);
            removals = List.copyOf(removals);
            reactivations = List.copyOf(reactivations);
        }
    }

    /** The plan stays as it is; the message says why (for example, that the goal is complete). */
    record NothingToPlan(String message, String transcript) implements Answer {}

    /** The provider answered, but the answer cannot be used, and why. */
    record Unusable(String reason, String transcript) implements Answer {}
}
