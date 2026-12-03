# Kernel design: ChatGPT gap analysis (sections 4 to 10)

This is a copy of the design the `kernel-model` branch follows. It is the final reply of a ChatGPT
conversation the user held on 2026-12-02, an "architectural gap analysis" of the branch at `b3dc2512`:
https://chatgpt.com/share/6b108424-8a48-83eb-b06c-6e28630366cd (the shared page needs a browser to
render). The roadmap's "Kernel migration" section and its `T4-K*` tickets take their phases K0 to K9
from section 7 below.

What was left out, and why:

- Sections 1 to 3 listed type conflicts in the first prototype (artifact and mutation models, version
  semantics, `TypeReference`, handler signatures, policy provenance) and the missing executable kernel.
  Ticket `T4-KA` (`91229127`, `37d4ae80`) resolved them, so they describe code that no longer exists.
- Earlier turns of the conversation (the original architecture proposal and the kernel class sketches)
  are not copied; the prototype commit `7d611555` carries their code.

How it was converted: the text is unchanged. Diagrams and layout widgets were rendered by the chat
UI and are replaced by tables or lists marked *[Diagram]* with the same labels. Heading levels were
shifted one down. Links point at the branch as ChatGPT read it and may have moved since.

For what the branch did with this plan, and what is still open, see
[kernel-model-review.md](kernel-model-review.md).

---

## 4. Architectural gaps in the existing Autobuilder implementation

This is where the analysis becomes more interesting. The existing implementation has evolved considerably beyond the architecture we discussed earlier this year.

I inspected the relevant portions of the following classes:

| Class | Size |
|---|---:|
| `GoalPlannerService` | 6,141 lines |
| `EvaluationAgent` | 1,507 lines |
| `CycleExecutor` | 820 lines |
| `MergeAgent` | 741 lines |
| `EvolutionAgent` | 486 lines |
| `AdaptiveExecutionEngine` | 417 lines |
| **Total** | **10,112 lines** |

These six classes represent important migration boundaries, although their collaborating services must also be considered.

### 4.1 GoalPlannerService — the largest concentration of responsibilities

The current [`GoalPlannerService`](https://github.com/michael-sandy-walker/autobuilder/blob/kernel-model/src/main/java/com/walpro/autobuilder/goal/GoalPlannerService.java) is much more than a planning service.

It contains responsibilities belonging to several distinct architectural domains.

| Existing responsibility | Proposed destination |
|---|---|
| Goal creation and lifecycle | Kernel |
| Goal relationships | Kernel |
| Goal selection and promotion order | Orchestration strategy |
| Acceptance criteria | Kernel goal domain |
| Criteria assessment | Evaluation capabilities |
| Criteria banking | Evidence projection |
| Goal metadata | Domain state or operational state, depending on meaning |
| Attempt identity | Execution domain |
| Purpose and specification management | Requirements capability |
| Build-related goal injection | Planning capability |
| Resume and regrounding | Recovery and evidence verification |
| Neo4j persistence | Persistence adapter |
| Relocated file references | Artifact integration capability |

I would not simply move this service into a different package. It needs to be decomposed according to the ownership of its state and decisions.

#### A particularly important discovery: criteria banking

The current implementation stores cumulative criterion satisfaction as:

```java
Map<Integer, Boolean>
```

This is persisted under the goal's `criteriaPassStatus` metadata.

The kernel instead models explicit `CriterionAssessment` records with evidence and assessor identities.

That is a significant semantic improvement, but migration is not straightforward.

| Existing model: goal metadata | Proposed kernel model: `CriterionAssessment` |
|---|---|
| Criterion 0: met | Criterion identity |
| Criterion 1: met | Assessment outcome |
| Criterion 2: not met | Artifact revision |
| | Assessor identity |
| | Supporting evidence |
| | Verification status |

The existing implementation already recognises that banked criteria may become invalid.

For example, `regroundActiveSubgoalsForResume()` deliberately discards previously banked criteria for active goals when resuming across run boundaries.

This is an important architectural observation: **Autobuilder already distinguishes remembered satisfaction from currently verified satisfaction.**

The kernel must preserve this distinction.

I would therefore introduce explicit assessment applicability and supersession semantics rather than merely translating every existing `true` value into a trusted positive assessment.

#### Another gap: graduation

`CycleExecutor.applyCompletion()` can inject micro-subgoals for structurally stuck criteria before marking the original goal fulfilled.

The proposed kernel completion evaluator, however, requires mandatory criteria to be satisfied and required subgoals to be fulfilled.

These are not equivalent semantics.

We need to distinguish:

- Actual fulfillment.
- Delegation of remaining obligations.
- Supersession of a goal.
- Partial completion.
- Abandonment.
- Subsumption into another goal.

Otherwise, the kernel will either reject legitimate legacy progress or permit fulfillment without adequate evidence.

This is a domain-model issue that cannot be solved by an adapter alone.

### 4.2 EvaluationAgent — evidence producer and authoritative decision-maker

The current [`EvaluationAgent`](https://github.com/michael-sandy-walker/autobuilder/blob/kernel-model/src/main/java/com/walpro/autobuilder/agent/evaluation/EvaluationAgent.java#L502-L515) performs several distinct operations:

- Produces evaluation outcomes.
- Interprets those outcomes.
- Updates mutation acceptance state.
- Updates goal progress.
- Issues orchestration requests.
- Persists mutation acceptance.
- Rolls back staged files.
- Records evaluation information in the graph.

The architectural problem is not the evaluation itself. It is the coupling between observation, interpretation, authority and side effects.

*[Diagram]* The current `EvaluationAgent` does six things in one place: **Observe** (builds, LLM, heuristics),
**Interpret** (scores, recommendations), **Decide** (mutation acceptance), **Persist** (metadata, graph),
**Rollback** (filesystem side effects) and **Steer** (signals, goal progress). The proposed split:
**Evaluation** produces evidence, the **Kernel** makes decisions, the **Runtime** carries out side effects.

There is a particularly important constraint documented at lines 502–506.

Mutation acceptance must become visible **within the same adaptive execution cycle**. Previously, deferring that update until after `AdaptiveExecutionEngine.runCycle()` caused downstream agents to see stale state and prevented the merge agent from becoming eligible.

This means that introducing an eventually consistent event consumer without careful consideration could reintroduce a previously fixed bug.

My recommendation is:

- Synchronous authoritative kernel command submission.
- Immediate access to the committed revision.
- Synchronous refresh of the orchestration read model where required.
- Asynchronous projections only for consumers that tolerate delayed visibility.

The Observatory can tolerate some projection delay. Same-cycle execution eligibility cannot necessarily do so.

### 4.3 MergeAgent — the most difficult authority boundary

The current [`MergeAgent`](https://github.com/michael-sandy-walker/autobuilder/blob/kernel-model/src/main/java/com/walpro/autobuilder/agent/merge/MergeAgent.java) is probably the most challenging component to migrate safely.

It does not simply apply an accepted mutation.

It collects variants, resolves file content, protects paths, applies deletions, performs build checks, rolls back changes, rejects contributing mutations and injects repair goals.

At lines 246–275, the implementation:

1. Reads existing artifact content.
2. Processes the available variants.
3. Writes the resulting content.
4. Registers the merge.
5. Accumulates contributing cycles.

Later, the build gate can roll back those writes and reject the contributing mutations.

#### The fundamental gap

The proposed kernel largely assumes:

```text
Accepted mutation → Integration → Published artifact
```

The existing Autobuilder actually supports something closer to:

```text
Accepted mutation A ─┐
Accepted mutation B ─┼─→ Merge synthesis
Accepted mutation C ─┘         │
                               ▼
                     New candidate content
                               │
                         Build verification
                               │
                      Publication or rollback
```

The integrated result may differ from every individually accepted mutation.

Consequently, accepting a mutation cannot automatically authorise arbitrary content derived from it.

I would introduce a separate `IntegrationProposal` domain concept.

For example:

```java
package com.walpro.autobuilder.kernel.domain.integration;

import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChangeSet;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;

import java.time.Instant;
import java.util.Set;

public record IntegrationProposal(
        IntegrationProposalId id,
        Set<MutationId> contributingMutations,
        ArtifactChangeSet proposedChanges,
        ActorId proposer,
        Instant proposedAt
) {

    public IntegrationProposal {
        contributingMutations =
                Set.copyOf(contributingMutations);
    }
}
```

This is an illustrative new contract, not an existing class.

The resulting integration proposal would itself require appropriate verification and authorisation.

This also gives us a much more natural foundation for Autobuilder's existing cross-project import and merge capabilities.

#### Staging versus publication

Another critical distinction concerns the compile probe.

The current evaluation path can stage candidate files on disk before deciding whether to accept them. On rejection, it rolls them back, sometimes preserving independently generated infrastructure.

We therefore need to distinguish several artifact states.

*[Diagram]* Artifact states, in order:

1. **Published revision** -- authoritative artifact state
2. **Working revision** -- experimental changes and staged files
3. **Candidate revision** -- immutable content submitted for evaluation
4. **Verified integration result** -- exact content approved for publication
5. **New published revision** -- committed authoritative state

The kernel should govern publication, not every experimental filesystem write.

Otherwise, the current evolutionary experimentation mechanism would become unnecessarily constrained.

The eventual objective should be isolated working trees or equivalent staging environments, with authoritative publication occurring only after the required checks.

### 4.4 EvolutionAgent — a relatively natural capability boundary

The current [`EvolutionAgent`](https://github.com/michael-sandy-walker/autobuilder/blob/kernel-model/src/main/java/com/walpro/autobuilder/agent/evolution/EvolutionAgent.java#L190-L233) already has several useful concepts:

- Evolution outcomes.
- Added, modified and deleted files.
- Evolution fingerprints.
- Execution attempts.
- Project differences.
- Mutation proposal telemetry.

These provide a natural starting point for the kernel's mutation model.

The primary missing distinction is between a generated candidate and an immutable registered proposal.

Currently, the evolution agent invokes:

```java
mutationApplier.applyRegularMutations(context);
```

It then computes a project diff and records the evolution attempt.

I would initially retain this behaviour but capture the resulting candidate as an immutable artifact manifest.

That manifest should identify the exact base and resulting content, including deletions.

Only then should a `ProposeMutationCommand` be submitted.

An existing evolution fingerprint may be useful for repetition detection, but it should not automatically be treated as a cryptographically reliable identity for an evaluated artifact revision without verifying its implementation.

### 4.5 CycleExecutor — coordination mixed with lifecycle authority

The current [`CycleExecutor`](https://github.com/michael-sandy-walker/autobuilder/blob/kernel-model/src/main/java/com/walpro/autobuilder/core/lifecycle/CycleExecutor.java#L639-L719) contains substantial goal completion logic.

It explicitly considers:

- Rollback state.
- Subgoal scope mismatches.
- Out-of-scope evaluations.
- Fulfillment heuristics.
- Accepted but unmerged mutations.
- Previous successful merges.
- No-operation evolution.
- Graduation into micro-subgoals.

These are not merely scheduling decisions.

Some are mandatory invariants, some are evidence requirements, and some are strategic policies.

| Existing rule | Proposed classification |
|---|---|
| Rolled-back content cannot justify completion | Kernel invariant |
| Evidence must apply to the correct goal | Kernel invariant |
| Out-of-scope work cannot establish fulfillment | Assessment applicability rule |
| Accepted work has not been integrated | Publication/completion invariant |
| Prior merge count | Legacy heuristic requiring reconciliation |
| Fulfillment confidence | Evaluation policy |
| Graduation | Goal restructuring operation |
| Selecting the next subgoal | Orchestration strategy |

The migration should preserve the behavioural reason for each rule rather than mechanically translate every conditional into a kernel invariant.

Some of these conditions are compensating for limitations of the existing state model. A stronger artifact and evidence model may eventually make them redundant.

### 4.6 AdaptiveExecutionEngine — preserve rather than replace

The current [`AdaptiveExecutionEngine`](https://github.com/michael-sandy-walker/autobuilder/blob/kernel-model/src/main/java/com/walpro/autobuilder/core/engine/AdaptiveExecutionEngine.java) already has a reasonably identifiable strategic responsibility.

It handles agent selection, fitness, constraint ranking, request urgency, participation windows, deliberation proposals and termination.

I would leave this component largely intact during the initial migration.

The architectural change should be in what its agents are permitted to do.

The adaptive engine selects operations. The kernel governs their authoritative consequences.

This separation would allow a future orchestration strategy to use entirely different mechanisms without changing the domain semantics.

---

## 5. The kernel model itself needs further refinement

Based on the source inspected so far, I would revise several aspects of our original kernel proposal.

| Area | Current gap | Priority |
|---|---|---|
| Artifact identity | File versus project versus revision scope | Critical |
| Mutation model | Old and new change representations coexist | Critical |
| Integration | Multiple accepted mutations can produce novel content | Critical |
| Evidence | Applicability to exact content and goal revision | Critical |
| State persistence | No executable journal/reducer pipeline | Critical |
| Goal lifecycle | Graduation, subsumption and delegated obligations | High |
| Assessment lifecycle | Supersession and invalidation | High |
| Authority | Trusted command context and enforcement wiring | High |
| Capability governance | Registration and certification without execution wiring | Later |
| Orchestration abstraction | Existing engine not yet extracted | Later |

### 5.1 KernelSnapshot is not yet a complete authoritative state model

The existing snapshot contains maps for artifacts, goals, mutations, integrations, capabilities and other entities.

However, several records required by the event model do not have corresponding state representations in the snapshot.

For example:

- Historical artifact revisions.
- Integration execution receipts.
- Verified integration receipts.
- Capability certifications.
- Registered policy descriptors.
- Explicit assessment supersession state.

Some of these could be obtained through separate journal-backed queries rather than stored directly in every snapshot.

But that decision needs to be made explicitly.

Otherwise, we will introduce events that cannot be reduced into sufficient state to validate subsequent commands.

I would also avoid requiring every command to load the entire historical state of Autobuilder indefinitely. The current snapshot is acceptable for a prototype, but larger deployments will eventually need scoped read models or aggregate-specific state loading.

### 5.2 The completion evaluator is currently too restrictive

The [`GoalCompletionEvaluator`](https://github.com/michael-sandy-walker/autobuilder/blob/kernel-model/src/main/java/com/walpro/autobuilder/kernel/lifecycle/GoalCompletionEvaluator.java) blocks a criterion whenever an applicable trusted negative assessment exists.

That makes sense for contradictory current evidence.

It does not make sense for an assessment that was subsequently superseded or invalidated by a new artifact revision.

For example:

1. **Artifact v12** -- criterion fails
2. **Artifact v13** -- corrective mutation integrated
3. **Artifact v13 assessed** -- criterion now passes

The negative assessment remains historically valid for v12, but must not prevent fulfillment based on v13.

The kernel should evaluate the applicability of evidence before interpreting its outcome.

This is particularly relevant to the existing criteria banking and regrounding mechanisms.

---

## 6. Proposed migration architecture

I would now refine our previous migration architecture into the following structure.

*[Diagram]* Layers, top to bottom:

- **Existing orchestration:** `AdaptiveExecutionEngine`, `CycleExecutor`
- **Existing agents and services:** Evolution, Evaluation, Planning, Merge
- **Migration / anti-corruption layer:** identity mapping, evidence capture, command bridge, shadow decisions, legacy projections
- **Evolution kernel:** goal lifecycle, mutation lifecycle, evidence, artifact identity, integration, authority
- **Authoritative journal:** state reconstruction, command idempotency
- **Content storage:** immutable candidates, artifact revisions

Existing behaviour is preserved during authority migration.

The migration layer should initially consume existing observations without modifying the current execution behaviour.

Only after equivalence and intentional differences have been established should it become an enforcement boundary.

## 7. Revised implementation roadmap

After inspecting the branch, I would change our original migration order.

In particular, I would introduce artifact identity and immutable candidate capture **before transferring mutation authority**.

| Phase | Step | Content | Exit criterion |
|---|---|---|---|
| K0 | Reconcile the kernel prototype | Resolve incompatible types, duplicate classes, handler signatures and package declarations. | Kernel compiles; domain tests pass. |
| K1 | Implement executable kernel infrastructure | Command submission, trusted context, handler registry, journal, reducer and replay. | Deterministic and idempotent command execution. |
| K2 | Establish artifact and candidate identity | Map legacy projects, files, mutations and exact content revisions. | Stable identities and reproducible candidate manifests. |
| K3 | Capture legacy evaluation evidence | Translate build, test, heuristic and LLM assessments without changing decisions. | Evidence traceable to exact candidate content. |
| K4 | Shadow mutation acceptance | Compare existing decisions against kernel decisions using captured observations. | Discrepancies understood and regression-tested. |
| K5 | Model integration synthesis | Represent multi-mutation merges, staged writes, independent fixes, receipts and rollback. | Integration replay and recovery scenarios pass. |
| K6 | Transfer mutation and publication authority | Kernel becomes authoritative for acceptance and publication; legacy metadata becomes a projection. | No bypass or competing authoritative writer. |
| K7 | Transfer goal lifecycle authority | Reconcile criteria banking, graduation, fulfillment, subsumption and regrounding. | Goal closure and resume regressions pass. |
| K8 | Extract capabilities and strategies | Wrap existing agents behind versioned capability contracts. | Alternative implementations can be substituted. |
| K9 | Introduce capability self-evolution | Independent certification, promotion, revocation and historical reconstruction. | Governed self-development demonstrated. |

## 8. The first implementation ticket

I would give the external development loop a tightly bounded ticket before starting any legacy refactoring.

### K0-01 — Reconcile the evolution kernel domain model

#### Objective

Establish a coherent, compilable and independently testable kernel prototype without modifying existing Autobuilder runtime behaviour.

#### Scope

- Consolidate `DomainId`, `DomainVersion`, `DomainReference` and `TypeReference`.
- Align semantic type implementations with the `TypeReference` interface.
- Remove redundant validation utilities and obsolete contract references after migrating their consumers.
- Replace `VersionId` with `ArtifactVersion` throughout the kernel.
- Consolidate artifact changes under `kernel.domain.artifact.change`.
- Update `Mutation`, `MutationProposal`, `KernelSnapshot` and affected invariants.
- Support creation, modification and deletion in artifact version validation.
- Align all command handlers with the trusted `DecisionContext` contract.
- Reconcile package declarations with physical package structure.
- Add focused domain and invariant tests.

#### Acceptance criteria

1. The project compiles.
2. No obsolete mutation-local `ArtifactChange` remains.
3. Artifact version semantics are consistent throughout the kernel.
4. Every concrete semantic type follows the agreed type convention.
5. All concrete command handlers implement the same handler contract.
6. Artifact creation, modification and deletion have positive and negative invariant tests.
7. Existing runtime behaviour remains unchanged.
8. The existing regression suite passes.
9. Kernel domain classes do not depend on legacy agents, Spring, Neo4j or filesystem implementations.

#### Out of scope

- Connecting the kernel to existing agents.
- Replacing goal persistence.
- Changing signal dynamics.
- Introducing authoritative kernel persistence.
- Implementing every proposed command or event.
- Restructuring the entire application into Maven modules.

#### Architectural constraint

The kernel remains a technology-independent prototype. No legacy dependency may be introduced merely to make the new domain model compile.

## 9. Overall assessment

**Architectural readiness** (qualitative assessment of the inspected branch, not measured test coverage)

| Area | Rating (0-5) |
|---|---|
| Domain-model foundations | Substantial (4/5) |
| Internal type consistency | Partial (2/5) |
| Executable kernel infrastructure | Initial (1/5) |
| Legacy migration boundaries | Developing (3/5) |
| Kernel test coverage | Not established (0/5) |
| Readiness for authority transfer | Initial (1/5) |

My main conclusion is that we should not regard the existing Autobuilder implementation simply as legacy code that needs to be replaced.

It contains accumulated behavioural knowledge that the proposed kernel does not yet fully represent.

The graduation mechanism, criteria banking, same-cycle visibility, multi-mutation integration, selective rollback and resume regrounding are all examples.

In fact, I would use the existing implementation as a source of requirements for the kernel itself.

**The migration must be bidirectional at the design level: the kernel improves Autobuilder's architectural boundaries, while Autobuilder's existing behaviour informs the kernel's domain semantics.**

That is how we avoid designing an elegant but less capable replacement.

## 10. Scope and limitations of this first analysis

I successfully retrieved the actual `kernel-model` branch and inspected selected kernel implementations and relevant portions of the six principal legacy classes.

However:

- I have not executed Maven or the regression suite. The compilation blockers identified above are based on source inspection.
- I have not yet traced every authoritative state writer across the repository.
- Collaborating services such as `MutationApplier`, `MutationSnapshotService`, `CompileProbeService`, `MergeRollbackService` and the goal graph persistence implementations require further inspection.
- The roadmap ordering and proposed `IntegrationProposal` are architectural recommendations, not existing repository implementations.
- No repository files have been modified.

The next part of the gap analysis should concentrate on **the complete mutation and integration lifecycle**, tracing every filesystem write, acceptance-state update, rollback, persistence operation and downstream consumer.

That would give us the first comprehensive authority-ownership map for Autobuilder — and a concrete basis for refactoring it around the kernel rather than merely adding the kernel alongside it.
