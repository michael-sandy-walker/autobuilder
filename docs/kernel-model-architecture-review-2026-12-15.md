# Kernel-model branch: architecture review (ChatGPT, 2026-12-15)

Kept for reference. This is the review ChatGPT wrote of branch `kernel-model`, pasted by the user on 2026-12-15.
The user made it authoritative for the T4-M work: "I'd rather like you to take that evaluation as authoritative
as it gets." The tickets it produced (T4-M reopenings, T4-MR..T4-MU) are in `.claude-memory/roadmap.md`, in the
"Modular architecture refactoring" track. The text below is the review as pasted; only the web formatting was
turned into Markdown. Its code head (`3d695055`) and status table are as the reviewer read them. An earlier,
different review by Claude is [kernel-model-review.md](kernel-model-review.md).

---

# Critical architectural review — Autobuilder `kernel-model`

The first correction is important: **the ticket status in your earlier review is no longer the current status, and even the newer status overstates the architectural achievement.**

I checked the `kernel-model` branch, its latest recorded implementation state, the architecture documentation, the package dependency test, and the T4-MO implementation.

The latest recorded state is:

**Branch** `kernel-model`

T4-MO closed

Latest recorded code commit: 3d695055 · 14 December 2026

| Area          | Current recorded status             |
| ------------- | ----------------------------------- |
| T4-MA – T4-MJ | Closed                              |
| T4-MK – T4-ML | Closed                              |
| T4-MM         | Closed                              |
| T4-MN         | Closed                              |
| T4-MO         | Closed                              |
| T4-MP         | Open / next architectural milestone |

**Recorded verification**

- 5,019 tests
- 0 failures
- 32 skipped
- One field trial of the new evolution provider
- No live run at the latest recorded handoff

Sources: [kernel-model branch](https://github.com/michael-sandy-walker/autobuilder/tree/kernel-model) · [Project resume state](https://github.com/michael-sandy-walker/autobuilder/blob/kernel-model/.claude-memory/project_resume_state.md) · [Latest code commit](https://github.com/michael-sandy-walker/autobuilder/commit/3d695055ad395f6cbf9c808a34ab153ee47d425d)

There is also a significant distinction between the latest notes commit (`cb001b1f`) and the latest code commit (`3d695055`). The notes explicitly identify the latter as the code head.

## 1. The fundamental problem with the delivered work

I think the central issue is that the refactoring gradually became a sequence of implementation tasks instead of a sufficiently rigorous architectural transformation.

These are not equivalent.

The original objective was not simply:

- Introduce a kernel package.
- Move classes into architectural packages.
- Add commands and handlers.
- Introduce capability interfaces.
- Make the tests pass.
- Remove some legacy paths.

The objective was to change **who owns the application's state, decisions, execution and evolution**.

That distinction matters throughout the review.

For example, consider these two implementations:

**Implementation A**

A `GoalPlannerService` calculates the next goal, determines whether it can be closed, updates the goal tree and writes a journal event.

**Implementation B**

The planner proposes a decision. The kernel validates the decision against authoritative state and invariants, commits the resulting transition, and publishes the resulting state. The planner cannot independently alter goal lifecycle state.

Both implementations can have a kernel, commands, events and tests.

Only the second establishes the intended authority boundary.

This is the standard I will use below: not whether a ticket delivered its named classes or tests, but whether it transferred the responsibility that justified the ticket in the first place.

# 2. Detailed assessment of the original T4-MA–T4-MP work packages

## 2.A. The kernel has become an executable authority boundary

*Substantially delivered*

This is arguably the most successful part of the refactoring.

The branch now has an actual command-processing pipeline:

1. A caller submits a typed `KernelCommand`.
2. The kernel checks whether the command is already committed.
3. It checks the expected journal revision.
4. It resolves the appropriate command handler.
5. It verifies actor authority.
6. It evaluates invariants and policies.
7. It produces domain events.
8. It applies the events to the state reducer.
9. It atomically commits them to the journal.

This is implemented in `KernelSubmissionService`, not merely described in an architecture document.

See [KernelSubmissionService.java](https://github.com/michael-sandy-walker/autobuilder/blob/kernel-model/src/main/java/com/walpro/autobuilder/kernel/KernelSubmissionService.java).

There are several genuinely important improvements here.

**What was delivered correctly**

- Typed commands and domain events.
- Explicit authority contexts and actors.
- Revision-based optimistic concurrency.
- Duplicate command detection.
- Invariant validation.
- Policy evaluation.
- State reduction through events.
- Versioned event envelopes.
- Replayable state.
- Content-addressed artifact storage.

The kernel also has two useful architectural tests:

- `KernelIsolatedCompileTest` compiles the entire kernel against the JDK alone.
- `KernelBoundaryTest` checks production imports against the public kernel contract.

This is considerably stronger than the original prototype.

**What remains problematic**

The biggest issue is that an authoritative decision boundary is not the same as an authoritative application architecture.

The kernel can decide whether a command is valid, but that does not automatically mean that every relevant application decision has been moved into the kernel.

Consider goal planning.

The kernel can authoritatively accept or reject a goal transition. However, the application still decides what goals should be created, what work should be prioritized, what evidence should be considered and what planning action should follow.

That division is legitimate to some extent. The planner should remain replaceable application intelligence.

The problem arises when the planner also owns lifecycle rules, completion logic, persistence decisions or competing interpretations of authoritative state.

**What should really have been done**

The kernel should have become the sole owner of all authoritative state transitions, with a complete audit of every former state-changing operation.

For each operation, the migration should have established:

- Who proposes the operation?
- Who validates it?
- Who authorizes it?
- Who commits it?
- Who owns the resulting state?
- Which components are merely projections?
- Can any component bypass the kernel?

This should have been proven through negative tests, not just positive command tests.

For example, a planner must be unable to close a goal by directly manipulating a goal object, a graph record or a JSON representation.

**My assessment:** The executable kernel is real. Its authority over the entire application is not yet demonstrated.

## 2.B. The agent architecture is moving towards capabilities

*Partially delivered*

The capability architecture is a meaningful improvement.

There are now typed capability contracts, versioned references, implementation digests, execution contexts, resource budgets and provider registration.

The `CandidateCapability` contract is a concrete example. It defines a structured request and three possible answer categories:

- Changes
- NothingToChange
- Unusable

This is better than treating every agent as an arbitrary Java service with an LLM invocation hidden inside it.

The capability registry also distinguishes between the built-in implementation and alternative providers.

See [CandidateCapability.java](https://github.com/michael-sandy-walker/autobuilder/blob/kernel-model/src/main/java/com/walpro/autobuilder/capability/api/CandidateCapability.java).

**Where the implementation falls short**

There are two different abstractions here that should not be confused.

1. An agent capability describes what an agent can do.
2. A capability provider describes an implementation of that capability.

The architecture needs both.

A capability should have a stable, versioned contract independent of its implementation. Implementations should be replaceable without changing the execution engine or the rest of the application.

The branch has established parts of this model, especially for evolution providers.

However, the entire cognitive architecture is not yet demonstrably interchangeable.

The planner, evaluation, merge and interpretation responsibilities still have substantial application-specific implementations. Having an `AgentCapability` abstraction does not prove that all these responsibilities can be replaced independently.

There is also a more fundamental issue: capabilities should not simply be another name for existing agents.

A capability should define:

- Its purpose and semantic responsibility.
- Its input and output contracts.
- Its required permissions.
- Its resource requirements.
- Its execution constraints.
- Its version and compatibility.
- Its verification requirements.
- Its lifecycle and provenance.

The agent or strategy selecting a capability should not own those rules.

**What should really have been done**

The migration should have started with a complete capability inventory.

Every existing agent and specialized operation should have been classified into:

- A capability.
- A strategy.
- A coordinator.
- A host service.
- A deterministic infrastructure operation.

Then the old implementation should have been migrated behind those contracts, with at least one alternative implementation demonstrating genuine substitution.

T4-ME delivered a foundation, not a universally replaceable agent architecture.

## 2.C. Adaptive orchestration has been separated from execution

*Substantially delivered, with limitations*

This is another successful part of the work.

The introduction of:

- `ExecutionEngine`
- `ExecutionStrategy`
- `AdaptiveExecutionStrategy`

establishes a separation between selecting execution and actually executing a role.

The technical documentation describes the adaptive strategy as selecting eligible roles, ordering them and executing them through a common engine.

See [Technical architecture documentation](https://github.com/michael-sandy-walker/autobuilder/blob/kernel-model/docs/technical.md).

This is a good direction.

It also aligns with the original intention: Autobuilder should not be constrained by a fixed sequence of agents.

**However, there is an important limitation.**

The current adaptive strategy is primarily a deterministic selection mechanism.

It uses deliberation proposals, validation, urgency, participation windows, constraints and priorities.

That is useful, but it does not yet demonstrate a fully autonomous orchestration architecture.

In particular, the architecture should distinguish between:

- The available capabilities.
- The current execution context.
- The strategy deciding what to execute.
- The authority permitting execution.
- The execution host actually performing it.
- The resulting evidence and state transitions.

The strategy should be replaceable independently of the execution engine.

The execution engine should not need to understand the internal reasoning of a particular strategy.

And neither should be able to bypass kernel-governed state transitions.

**What should really have been done**

The ticket should have delivered an independently replaceable orchestration policy, with at least two materially different strategies exercised against the same execution engine.

For example:

- A conservative strategy prioritizing verified progress.
- An exploratory strategy prioritizing uncertainty reduction.

The same capabilities, authority checks, execution contracts and kernel invariants should apply to both.

That would demonstrate actual strategic interchangeability rather than merely extracting the previous engine into an interface.

## 2.D. Evaluation and publication have stronger guarantees

*Strong delivery*

This is probably the most convincing application of the kernel architecture.

The branch now has a distinction between:

1. Proposing a mutation.
2. Evaluating a candidate.
3. Accepting or rejecting the mutation.
4. Preparing an integration.
5. Verifying the staged result.
6. Publishing the resulting artifact.
7. Recording the outcome.

`KernelArtifactPublisher` is particularly important.

It uses the journal and publication lock, checks the accepted contributors and staged integration evidence, and performs the publication through a controlled transaction.

See [KernelArtifactPublisher.java](https://github.com/michael-sandy-walker/autobuilder/blob/kernel-model/src/main/java/com/walpro/autobuilder/adapter/KernelArtifactPublisher.java).

The earlier architecture had a serious problem: multiple components could potentially write directly into the target project.

The migration removed the direct-write fallbacks and consolidated publication.

That is a real improvement.

**However, three limitations remain.**

First, evaluation and acceptance are not the same thing.

The evaluator should produce evidence and a recommendation. The kernel should own the authoritative acceptance decision and its consequences.

The current implementation moves that boundary considerably further, but the evaluator itself remains an application-level component.

That is acceptable provided its decisions cannot independently mutate authoritative state.

Second, artifact generalization remains unproven.

The kernel has artifact identities, versions, revisions, content references and change sets. That is a good domain model.

But the actual integration pipeline is still strongly oriented around filesystem trees, `Path`, `VerifiedTree`, builds and project publication.

A generalized artifact model must support different artifact types without requiring the kernel to know their technology-specific representation.

The earlier decision to defer the second artifact type to T4-MQ is particularly relevant here.

Third, publication safety does not automatically establish execution safety.

A correctly fenced publication pipeline can still receive a badly behaved or insufficiently isolated execution provider.

**What should really have been done**

The work should have demonstrated two independent artifact types using the same lifecycle contracts, without introducing artifact-specific branches into the kernel.

The evaluator, verifier, integrator and publisher should also have had independently replaceable contracts.

The first artifact type is substantially established. Generalization is not.

# 3. Where the architecture still has significant gaps

This is where I think the previous assessment was too generous.

Several tickets are closed, but their closure does not mean the underlying architectural problem has been solved.

## 3.A. The kernel is logically separated, but the application is not physically modularized

*Incomplete*

This is a particularly important distinction.

The branch has a large package hierarchy, including:

- `kernel`
- `persistence`
- `platform`
- `run`
- `capability`
- `agent`
- `goal`
- `adapter`
- `core`
- `roles`
- `controller`

The top-level package dependency graph is now checked by `LayerDependencyTest`.

That is useful, but it is not equivalent to a modular monolith with independently enforced module contracts.

The current root `pom.xml` still describes one Maven module. There is no Maven `<modules>` structure.

See [Current Maven configuration](https://github.com/michael-sandy-walker/autobuilder/blob/kernel-model/pom.xml).

### What the current dependency test actually guarantees

The test:

- Scans production Java sources.
- Finds references to top-level Autobuilder packages.
- Checks whether a package depends on the same or a higher layer.
- Requires new top-level packages to be registered in its layer list.

That establishes a useful acyclic package graph.

However, it does not establish:

- Independently compiled modules.
- Module-level public APIs.
- Encapsulation of internal packages.
- Restrictions on external dependencies.
- Complete enforcement of subpackage-level contracts.
- Runtime independence.
- A separate build boundary for the kernel.

There is another weakness worth noting.

`KernelBoundaryTest` checks import declarations. Its own documentation explicitly states that fully qualified references in method bodies are outside that check.

`KernelIsolatedCompileTest` compensates for this inside the kernel itself, but it does not provide equivalent enforcement for every application consumer of the kernel.

Sources: [LayerDependencyTest](https://github.com/michael-sandy-walker/autobuilder/blob/kernel-model/src/test/java/com/walpro/autobuilder/LayerDependencyTest.java) · [KernelBoundaryTest](https://github.com/michael-sandy-walker/autobuilder/blob/kernel-model/src/test/java/com/walpro/autobuilder/kernel/KernelBoundaryTest.java).

### What should really have been done

I would have expected something closer to:

**Target modular structure**

- **autobuilder-application** -- Spring Boot, REST, project launcher, configuration
- **autobuilder-execution** -- Execution hosts, capability providers, runtime coordination
- **autobuilder-orchestration** -- Strategies, deliberation, role coordination
- **autobuilder-evaluation** -- Evaluation, verification, acceptance evidence
- **autobuilder-kernel** -- Domain, commands, events, invariants, policies, authoritative state
- **autobuilder-contracts** -- Shared technology-independent contracts and identifiers
- **autobuilder-adapters** -- Persistence, Neo4j, filesystem, Maven and LLM adapters

This is illustrative, not a prescription to adopt exactly seven modules.

The important requirement is that the kernel cannot depend on the application, the application cannot reach into kernel internals, and infrastructure implementations cannot become hidden dependencies of domain logic.

A Maven multi-module structure, JPMS, or another mechanically enforced mechanism would be appropriate.

**My verdict on T4-MN:** The package-layering portion was delivered. The physical modularization originally expected was not.

Closing T4-MN without explicitly revising that acceptance criterion was premature.

## 3.B. GoalPlannerService remains a major architectural concentration

*Critical architectural gap*

This is one of the clearest examples of the difference between moving responsibilities and actually extracting them.

I inspected the current `GoalPlannerService.java`.

- **4,599** lines of Java source
- **56** fields
- **26** optional setter-injected collaborators

Measured from the current branch source.

[Inspect GoalPlannerService.java](https://github.com/michael-sandy-walker/autobuilder/blob/kernel-model/src/main/java/com/walpro/autobuilder/goal/GoalPlannerService.java)

The service still combines a substantial number of responsibilities.

It interacts with:

- Goal lifecycle.
- Goal graph state.
- Coverage analysis.
- Criteria grounding.
- Goal adoption.
- Completion verification.
- Test execution.
- Package verification.
- Boot verification.
- Protected paths.
- Seed requirements.
- Goal progress and transitions.

The journal is now a required collaborator, which is good.

But this does not mean the planner has been properly decomposed.

The 26 optional setter-injected collaborators are particularly revealing.

They suggest that the service still acts as a central integration point for numerous loosely connected responsibilities.

This is exactly the kind of architectural concentration that a modular refactoring should eliminate.

### What should really have been done

I would separate at least the following responsibilities:

| Responsibility              | Appropriate owner        |
| --------------------------- | ------------------------ |
| Goal creation and lifecycle | Kernel                   |
| Planning and decomposition  | Goal planning capability |
| Goal prioritization         | Planning strategy        |
| Criteria interpretation     | Evaluation capability    |
| Criteria verification       | Verification service     |
| Goal equivalence            | Goal adoption capability |
| Completion recommendation   | Completion evaluator     |
| Closure authorization       | Kernel                   |
| Goal tree projection        | Read-model adapter       |
| Coverage analysis           | Analysis capability      |

The planner should produce proposed changes to the goal structure.

It should not be the central service through which all goal-related functionality is coordinated.

The kernel should validate the resulting transitions.

And read-only consumers should obtain projections rather than depending on the planner.

**My assessment:** T4-MD delivered stronger lifecycle authority, but the planning architecture was not sufficiently decomposed. This needs dedicated corrective work.

## 3.C. Capability abstraction is not yet universal

This is closely related to 2.B, but the remaining problem is deeper.

The branch has successfully established a capability registration and governance mechanism.

However, it has not demonstrated that every significant operation in Autobuilder is now expressed through a capability contract.

Consider the difference between:

- An agent that happens to implement an interface.
- A capability that can be independently registered, selected, executed, evaluated and replaced.

The second is what the architecture needs.

There is also a distinction between a capability and a strategy.

For example:

- Evolution is a capability.
- Evaluation is a capability.
- Planning is a capability.
- The strategy deciding which capability to invoke is a separate concern.
- The execution host is another concern.

These should not collapse into one hierarchy of agent classes.

### What should really have been done

The architecture should have an explicit capability catalogue, with each capability declaring:

1. Its semantic contract.
2. Its input and output schema.
3. Its authority requirements.
4. Its resource limits.
5. Its version compatibility.
6. Its evidence requirements.
7. Its verification procedure.
8. Its lifecycle.

Then the execution engine should work exclusively with capability contracts.

Legacy agents could initially be wrapped, but the wrappers should be temporary migration adapters rather than permanent architectural endpoints.

## 3.D. Artifact generalization remains unproven

*Partially delivered*

The domain model is considerably better than before.

There are explicit:

- `ArtifactId`
- `ArtifactVersion`
- `ArtifactRevision`
- `ArtifactReference`
- `ContentReference`
- `ArtifactChangeSet`
- `ArtifactCreation`
- `ArtifactModification`
- `ArtifactDeletion`

This is the right direction.

But having a generalized artifact vocabulary does not prove that the system can manage arbitrary artifact types.

The current publication mechanism is still based on filesystem trees and build-oriented verification.

The deferred T4-MQ work is important because it was intended to demonstrate another artifact type without rebuilding the entire lifecycle.

### What should really have been done

The acceptance criterion should have been:

> Introduce a second materially different artifact type and take it through creation, modification, verification, acceptance, publication, versioning and rollback using the same kernel contracts.

The kernel should know the artifact identity and lifecycle.

It should not know how to build a Java project, render a document, deploy a package or inspect a database.

Those belong to adapters and capabilities.

Until a second artifact type passes that complete lifecycle, I would classify artifact generalization as a domain-model achievement rather than a proven architectural capability.

## 3.E. Knowledge and provenance remain unfinished

*Ticket closed, architectural objective incomplete*

T4-MK is now closed.

However, the recorded completion notes explicitly mention that prompt trust labels were left to T2-FU.

That matters because provenance is not just a matter of recording where an artifact came from.

Autobuilder needs to distinguish between different kinds of knowledge:

- User-provided requirements.
- Observations from execution.
- LLM-generated interpretations.
- Historical decisions.
- Verified facts.
- Rejected hypotheses.
- Derived conclusions.
- External information.
- Capability-generated evidence.

These have different levels of authority and reliability.

A model-generated interpretation should not silently become an authoritative fact merely because it was persisted.

Likewise, an old observation should not automatically be treated as valid for a newer project revision.

### What should really have been done

A consistent knowledge model should have been established, including:

- Provenance.
- Source identity.
- Project and run lineage.
- Creation and observation time.
- Validity and expiration.
- Trust classification.
- Verification status.
- Dependencies on other evidence.
- Contradictions and supersession.

The system should be able to answer:

*Why does Autobuilder believe this, where did the information originate, when was it true, and what would invalidate it?*

The journal should remain authoritative for decisions, but not every piece of knowledge needs to be a journal event.

The distinction between authoritative decisions, immutable evidence and derived knowledge should be explicit.

**My verdict:** T4-MK addressed important pieces of the problem, but closing it should not be interpreted as completing knowledge ownership and provenance.

## 3.F. Control-plane and execution-plane separation is incomplete

*Critical architectural gap*

T4-MM is closed, but I would be careful about what that means.

The current architecture has a logical separation between kernel-governed decisions and execution.

However, the capability implementation still executes installed Java providers inside the application process.

The `CandidateCapability.Request` even contains a `projectDirectory` field, documented as read-only.

That documentation is not an enforcement mechanism.

A Java provider executing inside the same process can potentially access filesystem resources beyond the paths it was granted through the capability contract.

Similarly, a classloader isolates class namespaces; it does not create a security sandbox.

The certification implementation uses a separate execution thread and timeout. That is useful for controlling ordinary execution, but interrupting a thread is not equivalent to terminating an isolated process.

See:

- [CandidateCapability.java](https://github.com/michael-sandy-walker/autobuilder/blob/kernel-model/src/main/java/com/walpro/autobuilder/capability/api/CandidateCapability.java)
- [CapabilityCertifier.java](https://github.com/michael-sandy-walker/autobuilder/blob/kernel-model/src/main/java/com/walpro/autobuilder/adapter/CapabilityCertifier.java).

### What should really have been done

The control plane should own:

- Capability registration.
- Permissions.
- Execution authorization.
- Resource allocation.
- Execution lifecycle.
- Evidence recording.
- Acceptance and promotion.

The execution plane should receive an authorized execution request and return a result.

It should not have unrestricted access to the application's internal state.

Ideally, untrusted or independently developed capabilities should execute in isolated processes or another enforceable sandbox.

This would also make it possible to introduce different execution providers without embedding their technology in the application.

**My verdict:** T4-MM delivered important lifecycle and authority improvements, but the execution isolation objective remains incomplete.

# 4. Testing and operational evidence

The test count is impressive, but I would not use it as the primary measure of architectural completion.

The latest recorded suite result is 5,019 passing tests, 0 failures and 32 skipped.

There is also meaningful operational evidence:

- A → B → A project lifecycle.
- Journal recovery.
- Interrupted publication recovery.
- Goal lifecycle restoration.
- Capability proposal and certification.
- Provider promotion and withdrawal.
- A field run reaching `GOAL_FULFILLED`.
- Verified artifact publications.

This is considerably better than a collection of unexercised domain classes.

However, the tests still need to answer a different question:

**Does the new architecture actually prevent the old architecture from reappearing?**

I would distinguish four levels of verification.

| Level                            | What it proves                                                                  | Current assessment    |
| -------------------------------- | ------------------------------------------------------------------------------- | --------------------- |
| Unit tests                       | Individual components work                                                      | Strong                |
| Integration tests                | Components cooperate                                                            | Strong                |
| Architectural tests              | Forbidden dependencies and authority bypasses are rejected                      | Partial               |
| Architectural substitution tests | Entire responsibilities can be replaced without changing the rest of the system | Insufficient evidence |

There are also operational concerns.

### Journal scalability

`FileEventJournal` currently reads the existing event list, appends to it and atomically rewrites the serialized journal.

That is a sensible prototype implementation for durability, but its append cost grows with journal size.

Furthermore, the journal uses a static JVM-wide writer lock, serializing writes across journal instances within that process.

`ProjectKernel` also reads and hashes journal bytes to determine whether its replayed view needs refreshing.

These choices are understandable for an initial implementation, but they are not yet a convincing long-term persistence architecture.

The recorded T5-CB work also identifies journal serialization behavior as an outstanding concern.

See [FileEventJournal.java](https://github.com/michael-sandy-walker/autobuilder/blob/kernel-model/src/main/java/com/walpro/autobuilder/persistence/FileEventJournal.java).

### Skipped tests

The 32 skipped tests also deserve attention.

The recorded T4-MN work previously identified four disabled tests around journal-versus-planner conflicts. They were subsequently reported as resolved, but the current 32 skipped tests should still be inspected individually.

A skipped test is not automatically a problem, but architectural conflicts should not disappear from verification simply because their tests were disabled.

### The missing test category

I would add explicit architecture acceptance tests for:

- A capability replacement without changing the execution engine.
- A planner replacement without changing lifecycle rules.
- A different orchestration strategy using the same capabilities.
- A second artifact type using the same artifact lifecycle.
- A provider attempting unauthorized filesystem access.
- A restart during every authoritative transition.
- A project running without the original legacy persistence structures.
- A project using only the kernel and its declared ports, without Spring Boot.

These tests would demonstrate whether the architecture is actually modular.

# 5. What the architecture actually looks like now

I would revise the original architectural assessment as follows.

## Current architectural maturity

- **Kernel and authoritative state** -- *Strong.* Commands, authority, invariants, journal, replay, artifact decisions and publication.
- **Capabilities and cognition** -- *Partial.* Typed contracts and provider substitution exist, but responsibilities are not universally interchangeable.
- **Adaptive orchestration** -- *Good foundation.* Execution and strategy are separated, but the strategy remains relatively constrained and deterministic.
- **Artifact and evaluation pipeline** -- *Strong, narrow scope.* Fenced publication and journal-governed acceptance work. Generalization beyond project trees remains unproven.
- **Knowledge and provenance** -- *Partial.* Journal authority is established for key decisions, but a comprehensive knowledge ownership model is missing.
- **Application services** -- *Weak.* Major service concentrations remain. Project-scoped interfaces have not eliminated application-level coupling.
- **Control/execution separation** -- *Partial.* Logical separation exists; independent execution isolation does not.
- **Physical modularity** -- *Incomplete.* A layered single-module Maven application, not yet a mechanically enforced modular monolith.
- **Governed self-development** -- *Partial.* Provider governance exists. Autonomous development and in-loop promotion of new capabilities remain unfinished.

There is another important observation.

The current `AutobuilderService` is still approximately 2,413 lines long and has 74 fields.

See [AutobuilderService.java](https://github.com/michael-sandy-walker/autobuilder/blob/kernel-model/src/main/java/com/walpro/autobuilder/core/service/AutobuilderService.java).

This means two of the largest architectural concentrations remain:

- `GoalPlannerService`: approximately 4,599 lines.
- `AutobuilderService`: approximately 2,413 lines.

Together, that is over 7,000 lines in two major services.

I don't consider line count itself an architectural defect. A large class can be cohesive. But in combination with the number of collaborators and responsibilities, these are strong indications that the application-level decomposition has not kept pace with the kernel work.

The refactoring has successfully introduced a new authority layer underneath a considerable amount of the old application architecture.

That is not yet the same as reorganizing the entire application around the new architecture.

# 6. What I would prioritize next

I would actually change the original priorities.

The original list assumed T4-MK through T4-MN were still open. They are now closed. I would not simply continue with T4-MP.

There are architectural obligations that should be reconsidered before starting architecture evolution.

## Priority 1 — Correct the application ownership architecture

*Highest priority*

This is where I would start.

The goal is not to split `GoalPlannerService` into ten smaller classes just to reduce its size.

The goal is to transfer responsibilities and state ownership.

I would establish dedicated corrective work for:

**A. Goal architecture**

- Separate goal planning from goal lifecycle.
- Separate goal projections from authoritative state.
- Remove direct graph and filesystem ownership from planning.
- Extract goal adoption, criteria analysis and completion evaluation.
- Make the planner a replaceable capability.
- Ensure all lifecycle decisions are kernel-governed.

**B. Cycle and run architecture**

- Separate cycle coordination from application lifecycle.
- Make execution attempts explicit and independently managed.
- Remove residual coordination responsibilities from `AutobuilderService`.
- Introduce proper project-scoped application services.
- Separate run state from application configuration and infrastructure.

**C. Application service decomposition**

Every major service should have an explicit responsibility and ownership contract.

A facade that delegates to 25 other services is not necessarily a good architectural result.

The objective is to eliminate competing ownership, not to distribute it across more classes.

## Priority 2 — Complete physical modularization

The current T4-MN result should be treated as an intermediate milestone.

I would create a dedicated completion ticket with:

- Actual module boundaries.
- Explicit module APIs.
- Maven dependency enforcement.
- Internal package restrictions.
- Kernel compilation independently of Spring.
- No application dependency from the kernel.
- No direct application access to kernel implementation internals.
- No circular module dependencies.
- Architectural tests that cannot be bypassed through fully qualified references.

The module boundaries should reflect actual responsibilities rather than arbitrary package groupings.

I would also require the existing application to build and run through the modular structure, not merely compile individual modules.

## Priority 3 — Complete execution isolation

This is essential before Autobuilder begins developing and executing increasingly powerful capabilities.

The execution host should provide:

- Explicit permissions.
- Filesystem isolation.
- Resource limits.
- Execution deadlines.
- Cancellation that actually terminates execution.
- Input and output serialization.
- Evidence collection.
- Reproducible execution context.

A capability should not obtain access to the application's filesystem simply because it is implemented in Java.

This is particularly important for future self-developed capabilities.

## Priority 4 — Complete knowledge and provenance ownership

I would revisit the remaining T4-MK objective.

It should become a proper knowledge architecture rather than another collection of memory-related services.

The kernel should own authoritative decisions, while knowledge stores and projections should preserve provenance and validity.

This also needs to apply to the information Autobuilder supplies to its own LLM.

The LLM must be able to distinguish what it knows, what it has inferred, what has been verified and what has merely been suggested.

## Priority 5 — Prove artifact generalization

I would not immediately expand artifact support.

First, introduce the second artifact type through the existing lifecycle.

If doing that requires substantial changes to the kernel, the abstraction is not yet sufficiently general.

If it requires only an additional adapter and verification capability, that is a much stronger result.

## Priority 6 — Resume governed self-development

Only after the preceding architecture is sufficiently stable would I make T4-MO's successor work a major focus.

The important distinction is that T4-MO implemented provider governance, but the complete self-development workflow still needs to be built.

More on that below.

# 7. My assessment of the remaining architectural risks

I would expand the original four risks into seven.

## Risk 1 — Facade accumulation

*High*

This is already visible in `GoalPlannerService` and `AutobuilderService`.

The refactoring can produce an impressive number of interfaces and smaller services while preserving exactly the same dependency structure.

That would be a failure.

The test for a successful extraction is whether ownership and decision-making have moved.

## Risk 2 — Permanent legacy adapters

*High*

The legacy execution and persistence paths have been reduced considerably.

However, every remaining adapter needs an explicit reason to exist.

An adapter needed for importing an old project format is legitimate.

An adapter that maintains a permanent second execution path is not.

I would require every compatibility adapter to have:

- A named compatibility purpose.
- A documented input/output contract.
- A removal condition.
- Tests proving it cannot become a competing authority.

## Risk 3 — Premature abstractions

*Medium*

The kernel now contains a substantial domain vocabulary.

That is useful, but it also creates the danger of introducing generic abstractions before the application has demonstrated the need for them.

For example, an artifact model with versions and content references is sensible.

But creating numerous abstract artifact providers without demonstrating a second artifact lifecycle would be premature.

The same applies to capabilities.

An interface is not proof of interchangeability.

## Risk 4 — Kernel overgrowth

*Medium*

The kernel should govern decisions and invariants.

It should not become the home for:

- LLM prompts.
- Spring services.
- Build tools.
- Filesystem operations.
- Neo4j queries.
- Planning algorithms.
- Application configuration.

The current JDK-only compilation test is a good safeguard.

I would preserve that property as the kernel grows.

## Risk 5 — False architectural completion

*High*

This is perhaps the most important process-related risk.

A ticket closes because its implementation and tests satisfy its stated definition of done.

But the definition of done can itself be insufficient.

T4-MN illustrates this: package layering was established, but the original physical modularization expectation was not met.

T4-MK illustrates it too: significant knowledge-related work was closed while an important provenance-related item was moved elsewhere.

The architecture needs independent acceptance criteria, not just implementation-specific ones.

## Risk 6 — Execution without enforceable isolation

*High*

This becomes increasingly dangerous as Autobuilder gains the ability to develop and install its own capabilities.

A provider must not be able to bypass its declared permissions.

A capability's implementation must not be trusted simply because its metadata claims to be safe.

Certification, authority and isolation are separate guarantees.

## Risk 7 — Self-development governance is mistaken for self-development

*High*

This leads to the most important issue with T4-MO.

The capability governance mechanism is useful infrastructure.

But being able to propose, certify, promote and withdraw a provider is not the same as Autobuilder developing that provider itself.

The distinction is essential for the next milestone.

# 8. The bigger picture: how close is Autobuilder to the intended architecture?

I would retain the two milestones, but I would revise their completion criteria.

## Milestone A — A genuinely modular, kernel-governed Autobuilder

*Not yet achieved*

The intended result is:

Autobuilder's existing functionality is reorganized around:

- A technology-independent kernel.
- Explicit authoritative state transitions.
- Replaceable capabilities.
- Interchangeable orchestration strategies.
- Generalized artifact contracts.
- Provenance-aware knowledge.
- Project-scoped application services.
- Isolated execution providers.
- Enforced physical module boundaries.

The current branch has achieved a considerable portion of this.

However, I would not call Milestone A complete until:

1. The major application services have been decomposed with genuine ownership transfers.
2. The kernel and its contracts are mechanically isolated.
3. Execution providers cannot bypass their permissions.
4. A second artifact type has completed the lifecycle.
5. Knowledge provenance has a coherent ownership model.
6. Legacy execution and state ownership have been reconciled.
7. The entire application runs through the new modular architecture.
8. These properties are verified independently of individual ticket completion.

I would also require an end-to-end development run through the new architecture, including restart, recovery and verified publication.

## Milestone B — A system capable of evolving its own architecture

*Not yet achieved*

This is where T4-MO and T4-MP become particularly relevant.

There is some real progress here.

### What T4-MO actually achieved

The latest implementation introduced:

- Provider JAR registration with provenance.
- Capability certification.
- Implementation digest verification.
- Promotion and withdrawal.
- Revocation and rollback.
- Version-specific authority.
- A second evolution implementation.

The second implementation was `ReasoningEvolution`, an installed in-application provider using medium reasoning effort.

The recorded field trial is interesting:

| Measurement                   | Result    |
| ----------------------------- | --------- |
| Candidate certification       | 3/5       |
| Built-in replay               | 3/5       |
| Selected alternative provider | 3 cycles  |
| Merged cycles                 | 2         |
| Subsequent action             | Withdrawn |

The recorded reasoning provider also cost approximately 5–15 times as much per evolution call as the built-in implementation.

This is valuable experimental work.

But there are two important mismatches.

**First: the promotion mechanism.**

The current T4-MO implementation still has the operator promoting providers.

Your subsequent architectural decision was different:

For self-development, promotion should happen inside the execution loop, through its own promoter actor, with operator review afterwards.

The operator's direct promotion should remain for externally proposed providers.

That is not yet implemented.

**Second: Autobuilder still needs to develop its own provider.**

The notes explicitly identify T4-FN as the work to make the loop build and propose its own provider.

It was deferred behind T4-M.

So T4-MO has delivered a governance mechanism that can govern provider changes. It has not yet demonstrated the complete autonomous self-development workflow.

There is also an outstanding T3-CH concern: certification should start automatically when a proposal is submitted, and a certified version should reach the operator through the appropriate interface.

The question of whether promotions persist across new runs was still open in the recorded notes.

See [T4-MO implementation and outstanding decisions](https://github.com/michael-sandy-walker/autobuilder/blob/kernel-model/.claude-memory/project_resume_state.md).

### What T4-MP should really achieve

I would define T4-MP much more rigorously than simply allowing the system to propose architectural changes.

It should establish a governed architecture evolution lifecycle:

## Architecture evolution lifecycle

1. **Architecture observation** -- Identify architectural limitations, dependency problems, capability gaps and opportunities.
2. **Architecture proposal** -- Propose a change to the architecture model, including affected modules, contracts and responsibilities.
3. **Impact analysis** -- Determine affected capabilities, dependencies, invariants, compatibility and migration requirements.
4. **Implementation** -- Develop the proposed architectural change through ordinary governed capabilities.
5. **Independent verification** -- Run architectural tests, regression tests, integration tests and relevant operational scenarios.
6. **Certification** -- Verify that the new architecture satisfies its declared contracts and acceptance criteria.
7. **In-loop promotion** -- The designated promoter authorizes the change based on its certification and governance rules.
8. **Post-promotion evaluation** -- Observe actual behaviour and allow operator review, rollback or revocation where appropriate.

The crucial requirement is that Autobuilder must eventually be able to change the architecture governing its own capabilities without bypassing the kernel that governs those changes.

That includes the possibility of proposing changes to its own module boundaries, capability contracts, execution mechanisms and architectural invariants.

It should not be able to silently redefine the rules by which its own changes are accepted.

# 9. My overall conclusion

I think the kernel-model branch has accomplished something important, but it has also reached a point where the ticket completion status is giving a misleading impression of architectural completeness.

Here is my assessment:

| Area                              | My verdict               |
| --------------------------------- | ------------------------ |
| Kernel domain and authority       | Successful               |
| Command/event architecture        | Successful               |
| Durable journal and replay        | Successful foundation    |
| Goal lifecycle authority          | Substantially successful |
| Goal planning architecture        | Incomplete               |
| Capability contracts              | Partially successful     |
| Adaptive orchestration            | Good foundation          |
| Evaluation and publication        | Successful               |
| Artifact generalization           | Unproven                 |
| Knowledge and provenance          | Incomplete               |
| Application service decomposition | Incomplete               |
| Control/execution separation      | Incomplete               |
| Physical modularization           | Incomplete               |
| Capability self-development       | Partially successful     |
| Architecture self-evolution       | Not implemented          |

## The architectural mistake I would avoid now

I would not ask Claude to continue with the next ticket in the existing sequence without first reconsidering the actual architecture.

The danger is that Claude continues implementing the architecture that has emerged from the tickets, rather than completing the architecture that was originally intended.

That could result in:

- More interfaces.
- More command types.
- More services.
- More adapters.
- More tests.
- More architectural terminology.

And still leave the same underlying responsibilities concentrated in the same places.

That would be a considerable amount of work without achieving the intended transformation.

**I would therefore introduce an explicit architectural reconciliation phase before T4-MP.**

Its purpose should be to compare three things:

1. The original intended architecture.
2. The architecture actually implemented.
3. The architecture still required to achieve the intended result.

Every discrepancy should become a concrete architectural gap with an implementation proposal and an independently verifiable definition of done.

I would specifically revisit T4-ML, T4-MM and T4-MN, even though they are closed. Not necessarily reopen the original tickets, but create corrective tickets for the missing outcomes.

The kernel itself should be preserved. There is no reason to discard the substantial work already delivered.

My recommendation is to stop treating the remaining work as a continuation of the original ticket sequence and instead treat it as completing a second architectural layer around the kernel.

**The most important distinction:** Autobuilder now has a kernel capable of governing significant parts of its own operation. It does not yet have a sufficiently modular application architecture in which all those operations are independently replaceable and governed.

That is the work I would finish before asking Autobuilder to evolve its own architecture.

I can turn this assessment into a concrete corrective roadmap for Claude, including the missing tickets, dependencies, implementation boundaries and strict architectural acceptance criteria, without losing the work already completed in T4-MA through T4-MO.
