# Autobuilder: a future-proof modular architecture

Architecture proposal, December 2026. Text copy of [Autobuilder-Future-Proof-Architecture.pdf](Autobuilder-Future-Proof-Architecture.pdf), kept so the proposal can be searched and quoted. The PDF is the original; diagrams are rendered here as text.

*From an autonomous software builder towards a capability-oriented, governed evolutionary system.*

Given the direction Autobuilder has taken, I would evolve its agent-oriented design towards a capability-oriented architecture with a minimal, technology-independent kernel. The question is no longer how to add another agent, LLM provider, programming language or development tool. It is how to incorporate technologies and development paradigms that cannot be anticipated today without redesigning the core every time.

Considering the external loop, autonomous ticket development, project imports, evaluation mechanisms, Observatory and long-term objective of self-development, extensibility should become a first-class architectural concern. This is an incremental evolution, not a rewrite.

## 1. Proposed high-level architecture

Layers, top to bottom:

```
Interaction & coordination
    Observatory / External loop / UI / API
Cognitive & strategy layer
    Planning / Reasoning / Learning / Roadmap evolution
Autobuilder kernel
    Goals / State transitions / Policies / Contracts / Provenance
Capability registry & runtime
    Discovery / Negotiation / Composition
Capabilities
    Evolution / Evaluation / Planning / Knowledge / Integration / Simulation
Technology adapters
    LLMs / Git / Neo4j / Containers / MCP / Compilers / External agents
```

The architecture combines microkernel, hexagonal (ports and adapters), event-driven, capability-based execution, modular monolith with optional distributed execution, and evolutionary architecture. The combination matters more than any individual pattern.

## 2. A minimal, technology-independent kernel

The kernel should contain the fundamental semantics of Autobuilder, not the implementation of its intelligence. It should know what a goal is, what constitutes a proposed change or evidence, what accepted and rejected state transitions mean, which capabilities are available, which operations are permitted, and how decisions and consequences are recorded.

It should not know what Java, Maven, Git, Neo4j, Claude, Ollama or even an LLM is. Future reasoning, generation and evaluation mechanisms should be accommodated without changing Autobuilder's fundamental identity.

| Stable kernel concept | Replaceable implementation |
|---|---|
| Goal | Ticket, roadmap item, specification |
| Reasoning | LLM, symbolic AI, hybrid reasoning |
| Mutation | Source code, configuration, graph transformation |
| Evaluation | Tests, formal verification, simulation |
| Knowledge | Neo4j, vector database, relational database |
| Execution | Local process, container, distributed worker |
| Integration | Git merge, semantic merge, model composition |
| Strategy | Signal-based, deterministic, learned |

The kernel should be small enough to be extensively tested, formally constrained and understood independently.

## 3. From agents to composable capabilities

```
Agent-oriented architecture
    Execution engine -> Planner / Evolution / Evaluation / Merge / Analysis

Capability-oriented architecture
    Strategy / orchestration -> Capability registry
        Composable capabilities
            Generate / Verify / Reason / Search / Transform / Integrate / Simulate / Learn / Discover
```

Agents would still exist, but become compositions of capabilities rather than permanently defined architectural primitives. An Evolution Agent could use source code generation, repository analysis, dependency resolution, abstract syntax tree transformation, compilation, documentation generation and historical solution retrieval. Each capability would be independently replaceable and reusable. A future agent could be assembled for a particular problem, subject to kernel policies.

### Capability contracts

```java
public interface Capability<I, O> {
    CapabilityDescriptor descriptor();
    CapabilityResult<O> execute(
        I input, ExecutionContext context
    );
}
```

```yaml
id: source-code-transformation
version: 2.1.0
provides:
  - artifact.transformation
supports:
  - language.java
  - language.kotlin
requires:
  - workspace.read
  - workspace.write
execution:
  isolation: sandbox
  deterministic: false
contracts:
  input: transformation-request/v2
  output: mutation-proposal/v1
```

The runtime could discover compatible capabilities based on requirements, permissions, availability, historical performance and resource constraints. New technologies could be introduced without modifying the execution engine.

## 4. Generalise the concept of an artifact

Source code should become one artifact type among many. All artifacts have identity, version and provenance.

| Artifact type | Examples |
|---|---|
| Source code | Java, Rust, Python |
| Knowledge | Graphs, models |
| Specification | Goals, contracts |
| Infrastructure | Deployment, IaC |
| Intelligence | Prompts, strategies |
| Digital assets | UI, designs |
| Data | Datasets, schemas |
| Evidence | Tests, evaluations |
| Architecture | Components, ADRs |

Each artifact type would have applicable capabilities for inspection, transformation, comparison, validation, versioning and integration. Merging Java projects, knowledge graphs and architectural models are different implementations of the same abstract integration problem. This relates directly to importing apples into peaches: evolve towards semantic artifact integration, with file-based merging as one implementation.

## 5. Separate the control plane from the execution plane

The external loop and Autobuilder share responsibility for directing evolution. Formalise this separation.

```
Control plane
    Goals / Roadmap / Policies / Strategy / Resources / Capability selection
        | Versioned commands, events and evidence
        | Explicit boundary between decision-making and execution
Execution plane
    Local LLMs / Remote agents / Build and test environments / Simulation

Observatory
    Cross-plane visibility, coordination and authorised intervention
```

This permits local RTX 3090 execution, remote models, specialised environments and future computational resources without coupling them to central decision-making. Multiple workers could cooperate on a goal. The Observatory becomes a client of the control plane rather than an alternative authoritative state source.

## 6. Make orchestration strategies interchangeable

Preserve the distinctive signal-based adaptive execution mechanism without assuming it must always be the sole orchestration mechanism.

| Strategy | Potential application |
|---|---|
| Signal-driven | Adaptive autonomous evolution |
| Deterministic workflow | Predictable development tasks |
| Dependency graph | Large parallel implementations |
| Hypothesis-driven | Research and experimentation |
| Multi-agent consensus | Complex architectural decisions |
| Search-based | Exploring alternative solutions |
| Learned policy | Optimisation based on previous runs |

```java
public interface OrchestrationStrategy {
    ExecutionPlan deliberate(
        SystemSnapshot snapshot,
        GoalContext goal,
        CapabilityCatalog capabilities
    );
}
```

The current AdaptiveExecutionEngine could become the first implementation, preserving existing behaviour while opening the door to other orchestration approaches.

## 7. Make knowledge and evidence first-class elements

| Memory / knowledge type | Purpose and examples |
|---|---|
| Operational memory | Current cycles, signals, active goals, execution state |
| Episodic memory | Historical runs, failures, decisions, outcomes |
| Semantic memory | Architecture, dependencies, domain concepts |
| Procedural memory | Successful strategies, reusable workflows, capabilities |
| Evidence ledger | Tests, measurements, provenance, verification results |

Neo4j could remain an important implementation, but the knowledge architecture should not be defined by its storage model. Distinguish observed facts from generated hypotheses and accepted conclusions. An LLM-generated claim should not automatically acquire the authority of a reproducible test result.

## 8. Architect for self-development explicitly

```
Level 3 - Architectural evolution
    Contracts, architecture, governance / Independent verification and approval
Level 2 - Capability evolution
    New tools, strategies, capabilities / Contract tests and controlled promotion
Level 1 - Artifact evolution
    Software and other target artifacts / Normal autonomous execution
```

Level 1 is what Autobuilder predominantly does today. Level 2 develops, benchmarks and proposes components that expand what it can accomplish, rather than merely implementing tickets in its own repository. Level 3 evolves the architecture that makes evolution possible.

These levels should not share unrestricted modification authority. A system must not modify its acceptance criteria simply because it cannot satisfy them. The kernel should be protected but not immutable, with independent verification, explicit authorisation and rollback mechanisms.

Reconstructing already implemented Autobuilder tickets using original descriptions and proven tests could become a permanent capability certification framework. New versions could be measured against historical development challenges before promotion.

## 9. Proposed physical module structure

Initially retain Java and Spring Boot and move towards a Maven multi-module modular monolith.

```
autobuilder/
  kernel/
    domain, contracts, lifecycle, policies
  runtime/
    orchestration, capability-registry, execution, event-journal
  cognition/
    deliberation, planning, learning, strategies
  capabilities/
    evolution, evaluation, integration, analysis,
    verification, discovery
  artifacts/
    source-code, specifications, architecture, knowledge
  knowledge/
    memory, provenance, evidence
  adapters/
    llm, git, neo4j, filesystem, containers, external-tools
  governance/
    certification, promotion, self-evolution
  interfaces/
    rest, cli, coordination
  bootstrap/
```

These are logical boundaries, not necessarily 40 separate Maven modules. Initially consolidate related components and enforce boundaries through ArchUnit and Maven dependencies. The kernel must not depend on adapters. Capabilities must not mutate authoritative state directly. Strategies must not bypass policy enforcement. The Observatory must not maintain a conflicting source of truth.

## 10. How future technologies could be integrated

| New technology | Architectural extension | Kernel changes? |
|---|---|---|
| New LLM architecture | Reasoning adapter | No |
| Symbolic reasoning engine | Reasoning capability | No |
| New programming language | Artifact handler and toolchain | No |
| Formal verification engine | Verification capability | No |
| MCP-compatible service | External tool adapter | No |
| Distributed agent network | Execution provider | No |
| Visual software development | Artifact type and capabilities | No |
| Semantic code merging | Integration capability | No |
| New learning algorithm | Strategy implementation | No |
| New goal semantics | Kernel contract evolution | Possibly |

The objective is not an immutable kernel. Changes should occur because fundamental semantics need to evolve, rather than because a new technology appears.

## 11. How to migrate the existing Autobuilder

Create a parallel architectural roadmap rather than interrupting the existing functional roadmap.

| Phase | Work |
|---|---|
| 01. Boundary discovery | Analyse dependencies, identify coupling, establish architectural fitness tests. |
| 02. Extract stable contracts | Separate goals, mutations, evaluations, execution results and policies from technology-specific implementations. |
| 03. Capability registration | Wrap existing agents and tools without changing behaviour. |
| 04. Extract orchestration strategies | Preserve the adaptive execution engine as default. |
| 05. Generalise artifact handling | Introduce typed artifacts; migrate source-code and merge operations. |
| 06. Separate control and execution | Durable execution contracts, state ownership and worker isolation. |
| 07. Capability self-development | Propose, develop, certify and register new capabilities. |
| 08. Governed architectural evolution | Controlled evolution of architectural contracts with independent validation. |

Each phase should preserve existing functionality and pass the regression suite. Avoid premature microservices, Kubernetes, distributed message brokers or universal plugin frameworks. Permit distributed deployment without requiring it.

## 12. Architectural fitness functions

Architectural boundaries must be executable constraints, not merely documentation, because Autobuilder participates in its own development.

| Fitness function | Purpose |
|---|---|
| Module dependency tests | Prevent architectural erosion |
| Capability contract tests | Ensure interchangeable implementations |
| Historical ticket replay | Measure development competence |
| Event replay tests | Verify state reconstruction |
| Provider substitution tests | Detect technology coupling |
| Permission isolation tests | Prevent unauthorised modifications |
| Performance benchmarks | Detect evolutionary regressions |
| Version compatibility tests | Preserve interoperability |

These become part of the evaluation mechanism for Autobuilder's own development, protecting against unintended architectural degradation.

## 13. What this would ultimately make Autobuilder

```
First generation - Autonomous software builder
    Uses intelligence to develop software
Second generation - Extensible evolution platform
    Composes capabilities to evolve different artifact types
Third generation - Governed evolutionary system
    Develops and improves the mechanisms through which it performs evolution
```

The third generation is closer to the original long-term ambition. The external loop, roadmap, ticket generation, project imports, adaptive execution, self-development experiments and Observatory would have explicit architectural positions within a coherent system.

### The central design principle

Separate the mechanism of evolution from the things being evolved - including, eventually, the mechanisms of evolution themselves.

### Qualification and next step

This proposal is based on previous architectural discussions and the known development trajectory, rather than a fresh, complete inspection of the latest repository revision. Some boundaries may already partially exist. The proposed module structure, capability contracts and evolutionary levels are recommendations, not descriptions of the current implementation.

The next step should be an architectural gap analysis against the current repository before turning this into implementation tickets. This could become Autobuilder's next-generation architectural roadmap without replacing its existing functional roadmap.
