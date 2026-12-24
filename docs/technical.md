# Autobuilder -- technical documentation

How Autobuilder is built: the cycle that drives it, the agents and the contracts they answer in, every check a
change passes on its way to being merged, how a run decides it is finished or stuck, what it asks then, how it
talks to the model, what it keeps, and how it is measured. Each part names the class or configuration key it
describes, so it can be checked against the code (`scripts/doc_check.py`) and read next to it.

For what Autobuilder does and how to use it on a project of your own, see [functional.md](functional.md). The
generated configuration reference is [configuration.md](configuration.md).

Contents: 1 the shape of the system -- 2 the cycle -- 3 the agents -- 4 what the evolution agent is shown --
5 from a proposed change to a merged one -- 6 deterministic repairs -- 7 the completion edge -- 8 goals and the
specification -- 9 brakes, halts and rewind -- 10 starting and resuming a run -- 11 the stuck layer -- 12 the
model client -- 13 the graph, the trace and what a run keeps -- 14 the REST surface and the browser pages --
15 profiles and configuration -- 16 tests and the measurement apparatus -- 17 design rules the code follows --
18 Autobuilder's own tickets and their review.

---

## 1. The shape of the system

Autobuilder is a Spring Boot application (Java 21) that changes a *target project* toward a stated goal, one
cycle at a time, using a language model for the parts that need judgement and deterministic code for
everything that can be decided without one. It runs against a local model behind an OpenAI-compatible endpoint
(`llm.api.url`, `llm.api.model`); Neo4j keeps the history of every run.

A target lives in its own directory, `file.base-path`. It has no default: started without one, the app opens a
home context (port 8080) where a project is chosen, and the run context is then started on it; a project named
at startup is started at once through the same launcher (`home/ProjectLauncher`). Inside it:

| Path | What it holds |
|---|---|
| `bootstrap/seed.txt` | the specification -- the goal, in prose |
| `bootstrap/seed.obligations.txt` | the specification split into checkable obligations (section 8) |
| `bootstrap/protected-paths.txt` | paths the loop may not write, and declarations it may not change |
| `bootstrap/yardstick`, `VERSION`, `CHANGELOG.md` | for a toy case: its scoring script and its version history (section 16) |
| `output/` | the project being built or changed -- the only place the loop writes code |
| `meta/` | the loop's own state: `GoalStack.json`, `run-identity.json`, `stuck-ledger.json`, the adoption manifest, the preserved artifact, the run end report |
| `mutations/`, `snapshots/`, `checkpoints/`, `checkpoint-archive/` | candidate changes and tree copies for rollback, rewind and branching |
| `logs/` | `autobuilder.log` and `behaviour.ndjson`, the structured event trace |

The top-level packages form layers, and a package depends only on layers below its own (checked by a layer test, T4-MN), bottom first: `util`/`event`, `model`, `settings`, `kernel`, `persistence`, `platform`, `run` (the cycle context, signals and every record the context carries), `port`, `client`, `investigate`, `graph`, `structure`, `build`, `protocol`, `analysis`, `capability`, `agent`, `goal`, `adapter`, `core`, `roles`, `observability`, `config`, `controller`, `tools`, `home`, and the application class.

Packages, by responsibility:

| Package | Responsibility |
|---|---|
| `core.service`, `core.lifecycle`, `core.engine`, `core.deliberation` | the cycle: scheduling, the context it carries, which agent runs, convergence |
| `kernel` | goal, mutation, integration and capability decisions committed to the project journal |
| `capability.api` | execution contracts between the Spring application and kernel decisions |
| `adapter` | the adapters between the Spring application and kernel decisions (above `goal`: they read the goal tree) |
| `agent.*` | the agents (planner, evolution, evaluation, merge, interpretation) and their model adapters |
| `protocol.*` | what each agent is asked (prompt contracts and prompt blocks) and how its answer is read (parsers) |
| `goal` | the goal tree, the specification's obligations, coverage, closure |
| `core.build` | everything that builds, runs or reads the target's code: probes, gates, guards, structural questions |
| `core.build.inject` | deterministic compile fixes (section 6) |
| `core.mutation` | rejected-proposal memory (the classification of compile blockers is in `build`) |
| `core.stuck` | the stuck layer: one home for "the loop is not getting anywhere" |
| `core.investigate` | questions an agent asks of its own run: the run's logs and the project's files as they are now |
| `core.checkpoint`, `core.merge`, `core.persistence`, `core.retention` | snapshots, rollback, rewind, branches, lineage merges, end-of-run state, pruning |
| `core.init`, `core.coldread` | start modes, run identity, resume, the target catalogue, reading an unknown project |
| `analysis.*` | heuristics, diff, structure queries, scope, coverage and problem analysis |
| `client` | the model client: budgets, output bounds, the circuit breaker, record/replay |
| `graph.*` | Neo4j: every agent's actions and results, run and lineage identity |
| `observability`, `controller` | the behaviour trace, readouts, the REST surface, the browser pages, narration |
| `tools.*` | source summarising, structural diffs, hash tracking, diagrams |

---

## 2. The cycle

`RunCoordinator` is the entry point: the one way into a cycle, under the run lock every command also takes. With
`autobuilder.scheduler.enabled` it runs a cycle, waits `autobuilder.scheduler.inter-cycle-delay-ms`, and runs the
next; without it, cycles run on request (`POST /autobuilder/cycle`, `POST /autobuilder/evolve`). It holds the run's
state between cycles (the carried `CycleContextData`, the pause) and applies what each cycle reports back.
`CycleCoordinator` runs one cycle in order: the previous cycle's result (halt, goal fulfilled, the exhaustion ladder,
the stagnation breaker -- the strategy's `Continuation` decides, `RecoveryCoordinator` rewinds), the cycle boundary, the executor,
and the work after it. Before the first cycle, `ProjectLifecycle` and `StartModeService` decide whether the run may
begin at all (section 10).

`CycleContextCoordinator` prepares a cycle: it builds the `CycleContextData` (the immutable record every agent reads and
returns a changed copy of -- the current goal and subgoal, the live tree, the last build and probe outcomes, the
open requests, the participation windows, the last rejection reasons). `CycleExecutor` runs it and the steps after
it: scope guard, merge bookkeeping, criteria banking (`flushPendingCriteriaIfNotRolledBack`), subgoal completion
(`applyCompletion`, through `SubGoalFulfillmentHeuristic` and `GoalCompletionDecider`), the interpretation, and
last the strategy's own end of the cycle (`ExecutionStrategy.endCycle`: the adaptive one ages the signals and asks
for a replan when cycles turn in place, `SignalAging`). `CycleCoordinator` checkpoints and applies the brakes of
section 9. `ContextLineageTracker` decides which context fields survive into the next cycle and for
how long.

`ExecutionEngine` drives the cycle: it asks the configured `ExecutionStrategy` (`autobuilder.engine.strategy`, default
`adaptive`) for the next step, has it carried out, and shows the strategy what came of it, until the strategy ends the
cycle. A step names a capability of the run. The strategy reads the cycle through a `StrategyView` and changes nothing
itself; its own signals (open requests, participation windows) it hands back as a value. `CycleSteps` holds the cycle's
context and is the one place a step is carried out, by the `StepCoordinator` of the capability named --
`PlanningCoordinator`, `CandidateCoordinator` (evolution), `EvaluationCoordinator`, `IntegrationCoordinator` (merge) --
with the model calls attributed to that capability. The default, `AdaptiveExecutionStrategy`, is an explicit selection pass:

A second strategy, `workflow` (`WorkflowStrategy`), takes the same steps in the same order every cycle -- plan when no
subgoal is in work, evolve, evaluate, merge -- carries no signals from cycle to cycle and gives a subgoal up after
`autobuilder.engine.workflow.cycles-per-subgoal` cycles. It is a yardstick for what the adaptive selection adds. Start a
run of it with `--autobuilder.engine.strategy=workflow`.

1. **Halt** -- a pause or a terminal fact ends the pass before it starts.
2. **Candidates** -- `DeliberationService` decides which roles may run in this cycle (rule-based, no model call;
   `RuleBasedDeliberationProposer` proposes, `DefaultDeliberationValidator` validates, `DeliberationExecutionGate`
   applies the result).
3. **Ordering** -- the candidates are ordered by explicit constraint, the urgency of open requests addressed to the
   role, the role's participation window, and base priority; ties go by pipeline order
   (planner, evolution, evaluation, merge).
4. **Steps** -- what is eligible is used in that order until the cycle merges or none is left. What an
   earlier step made eligible gets a second pass in the same cycle. `ExecutionEligibilityExplainer` logs why
   each role ran or was skipped.

### Fenced kernel execution

`meta/kernel/project-events.json` owns the published artifact versions and goal lifecycle; every write into
`output/` -- merges, repairs, imports -- goes through `KernelArtifactPublisher` (there is no other route). `GoalProgression` and `GoalSelection` still decide which goals to work on.
Neo4j and GoalStack receive the committed goal status and are repaired from the journal on resume.

When the strategy names evolution,
`JournalCandidateCapabilities` can invoke an installed `CandidateCapability` instead of the legacy language
model provider. A compatible version must be registered, independently certified and separately promoted.
The host sets `autobuilder.kernel.capability-execution.writable-paths` by `namespace:name@version`, or names a
provider in `whole-project` (`namespace:name`, every version) to let it write any file of the project. Only the
built-in's answer is taken when the journal does not admit it; any other provider's then falls through to the next,
the built-in last. Each
governance decision is taken by an actor of its own role, granted for that version only: the proposer registers,
the certifier certifies (T4-MO), and the operator promotes, withdraws, revokes and rolls back through the
endpoints below. The kernel refuses a promotion or rollback by the version's proposer or certifier. One version of
a capability is selectable at a time: promoting or resuming one suspends the others that were active; a suspended
version can be resumed while its certificate holds, a revoked one cannot. Certification binds the descriptor and
installed implementation bytes to the stored report. A candidate carries the executor, goal and attempt recorded by the journal, and follows
the usual staging, evaluation and fenced publication path. The current provider contract runs installed Java
code in-process. The kernel checks the candidate's write scope and deadline when it admits the proposal.

### What replaced "signals"

Earlier versions steered the cycle with stored signals that decayed over time. They were replaced by three
mechanisms that cannot go stale, each in `core.lifecycle`:

- **Derived facts** (`DerivedFacts`) -- predicates computed from the context where they are read, never stored.
- **Requests** (`ChannelRequest` on the `RequestChannel`) -- a message from one mechanism to another, with the
  urgency its issuer stated, consumed on read or expiring visibly after a stated number of cycles.
- **Participation windows** (`ParticipationWindows`) -- one open window per role, with a boost and a horizon,
  aged once per cycle.

The names survive as vocabulary: `SignalType` and `BasicSignals` name the kinds of requests, windows and
switches, and `SignalReadout` renders all three in one shape for prompts and snapshots (`Signal` is only that
readout's carrier). `PUT /autobuilder/signals/{name}` is the operator's poke: a request kind is queued with the
given urgency, a role name opens or revokes that role's window, a switch such as `SYSTEM_PAUSED` is set or
cleared.

---

## 3. The agents

Each agent lives in `agent.<role>`, has a prompt contract in `protocol.<role>` and an answer parser beside it, and
calls the model through `LLMAgentProtocolInvoker` (which re-asks once with the reason when an answer does not have
the required shape). The invoker can also take a question before the answer: when a caller passes a `consult`
function and the model's first reply is a question, the reply to it is added to the same conversation and the model
answers again; that exchange is not a failed attempt, and only one is allowed per call (section 4, the log
question).

The planner's system prompt ends with the **capability manifest** (`SystemCapabilityManifest`): what
happens to the files an agent writes -- compiled before acceptance, a missing library declared, and before the goal
is declared complete packaged, tested and started -- each line read from the switch of the check that does it
(`BuildExecutor`, `PackageGate`, `TestRunGate`, `BootGate`, `LogConsultation`), so it cannot describe a check that
is off. It tells the planner that "the tests pass" is a criterion the system checks, while a goal whose only step
is to run or inspect something has no file to change.

| Role | Class | What it decides |
|---|---|---|
| planner | `PlanningCoordinator` | splits the goal into subgoals, each with acceptance criteria; replans on request |
| evolution | `CandidateCoordinator` (`EvolutionBriefing` builds the request, `BuiltInEvolution` answers it) | proposes the change for the current subgoal |
| evaluation | `EvaluationCoordinator` | judges the proposed change against the subgoal's criteria, with the heuristics' vote |
| merge | `IntegrationCoordinator` | applies an accepted change and records it |
| interpretation | `DefaultInterpretationAgent` (`InterpretationService`) | reads each cycle's outcome back into the context for the next cycle's prompts |

Smaller model roles, each a single question with a structured answer:

- **scope review** (`DefaultSubgoalScopeGuard` over `BuiltInScopeReviewer`) -- whether a produced diff belongs to the
  subgoal it was made for; an answer that it does not blocks the progress from being applied (the planner, not the guard,
  reconciles);
- **criteria grounding** (`CriteriaGroundingService` over `BuiltInCriteriaGrounder`) -- whether each acceptance criterion is one the specification
  states (`SPEC`) or one the loop added (`AUTHORED`), stamped per criterion (`CriteriaBinding`); authored criteria
  are advisory and cannot block closure;
- **goal equivalence** (`GoalAdoptionService`) -- whether two goal descriptions name the same work, the one notion
  of "duplicate" every consumer uses;
- **build-error classification** (`BuildErrorClassifierAgent`) -- a build failure's category and the missing
  artifact or symbol, with the pattern matcher `BuildErrorClassifier` as its fallback;
- **input comparison** (`InputComparison` over `BuiltInInputComparison`) -- how an input brought in differs from the project,
  what a decision rules out, how a conflict can be resolved; advice, the person decides;
- **still done** (`StillDoneCheck` over `BuiltInStillDone`) -- at closure, whether what a removed type did is still done;
- **the terminal agent** (`TerminalAgent` over `BuiltInDiagnostician`, which names the commands) -- read-only commands in a copy of the tree (section 11);
- **the log investigator** (`LogInvestigator`, through `LogConsultation`) -- answers a question an agent asked
  about its own run. It never sees a source whole: it probes one step at a time and sees each result before the
  next -- `search`, `read` and `count` over the run's logs, and `files`, `find` and `open` over the project's files
  as they are now (`ProjectTree`, read-only) -- up to eight probes, then answers citing the lines it rests on.
  Nothing in it knows a log's format. It is told that a file copied into a log is that file as it was when logged,
  so "what does this file contain" is read from the project and "what happened" from the logs.

---

## 4. What the evolution agent is shown

`EvolutionProtocolContract` builds the prompt; `EvolutionBriefing` adds the blocks read from the run and the project as
the request's evidence sections, and `BuiltInEvolution` adds the log and reference offers, each within the prompt
budget `PromptTokenBudget` computes (`llm.api.context-window-tokens` minus `llm.api.response-reserve-tokens`). A
block that does not fit is left out whole and counted, never cut.

**Source and structure**

- **The source of the existing files the work names** (`SubgoalSourcePromptBlock`): files the subgoal, the goal or
  the last rejection mentions, ordered so the class to change comes first (a file the last answer could not
  edit; then the subgoal's own files; then files the work may write; then read-only ones). A file too large to
  show whole is shown as **parts**: the members the work names, each exactly as the file has it (methods, fields
  and nested types), and -- for a file the work may change -- the **end of its type**, the last member and the
  closing brace, where a member the work adds goes. A file is never cut mid-way.
- **The paths and declarations it may not change** (`ProtectedPaths`), with every write refused since the last
  prompt.
- **The API of the dependencies the work uses** (`DependencyApi`): the classes of every dependency package the tree
  or the last failed attempt imports (an invented class is shown absent), the public members of every imported
  class, and the packages of a library the goal names -- read from the project's own jars.
- **Where routes are actually served** (`ServedPrefixPromptBlock`), when the configuration adds a prefix the code
  never mentions; the parts of a target's briefing the subgoal is about (`BriefingSource`).

**What happened last time**

- **Why the previous attempt was rejected** (`RejectionFeedbackPromptBlock`): the reasons the evaluator and the
  heuristics recorded, relayed verbatim.
- **The previous compile errors** (`CompileDiagnosticPromptBlock`, from `CompileAuthorErrors`), and targeted
  versions of them: a member missing on an existing type (`MissingMemberPromptBlock`, reversed for a protected
  type -- use what it declares), a type to create (`MissingTypePromptBlock`), a call on a wrapped value
  (`UnwrappedContainerPromptBlock`), a type declared in a second package (`PackageFragmentationPromptBlock`), a
  change that was rolled back (`RolledBackPromptBlock`), the last build result (`BuildResultPromptBlock`).
- **The project's own test run** of the tree as it is (`TestRunPromptBlock`): what fails, with each failure's
  message and, for a parameterized case, the row it ran with (`ParameterizedCaseInput`); tests that do not compile
  are reported with the compiler's errors.
- **Values the code was observed to return** (`ObservedBehaviour`, `ValueObservationProbe`), kept for the run.
- **The stuck layer's answers** to failures that kept repeating (section 11); a standing answer about the tree
  stays in the prompt.
- **One question of its own** (`LogConsultation`), on a retry only -- when the last attempt was rejected. The
  prompt offers it: a reply of `#LogQuestion <question>` is answered by the log investigator (section 3) inside
  the same conversation, and the model then writes its change. The prompt otherwise carries the last attempt's
  errors only; the question reaches everything the run has done, and what the files contain now. Switch:
  `autobuilder.log-consultation.enabled`.
- **One question of a kept source** (`ReferenceConsultation`), while the subgoal descends from the goal a
  capability import landed as and the capability's source was kept beside it
  (`meta/inputs/<input>/reference/`): a reply of `#ReferenceQuestion <question>` is answered by the same
  investigator reading that source's files.
- **What a kept source already answered** (`ReferenceConsultation.answersBlock`): every answered question is kept
  with its input (`meta/inputs/<input>/reference-answers.json`; the same question asked again replaces its
  answer) and shown, newest first within the budget, to the work under the import's goal and -- while that input
  is the project's newest -- to all other work too. The source does not change, so its answers stay true; the
  work that follows the asking cycle (a test for the code, a repair, a rewrite) runs under goals that are
  siblings of the import's goal. The file is part of what a checkpoint captures. The log question's answers are
  not kept: they describe a run that moves on.

**Context**

- the open problems (`ProblemContextPromptBlocks`,
  from `DefaultProblemDetector`), what the specification asks that the plan does not yet say
  (`SeedCoverageAnalyzer`), and earlier abandoned work on the same topic (`AbandonedGoalQueryService`).

### How an answer becomes a change

`EvolutionResponseParser` reads fenced blocks headed with a language tag and a path. A block ends at three
backticks **on a line of their own** (`FencedBlocks`) -- never at three backticks inside a line, which a source
file may legitimately contain. An existing file is changed by an **edit block** (`EditHunks`):

````
```edit [src/main/java/org/sample/Quill.java]
<<<<<<< SEARCH
the lines as they are now
=======
the lines that replace them
>>>>>>> REPLACE
```
````

Each SEARCH part must occur exactly once in the file as it is; zero or several matches refuse that file's edit
with the reason, which the model is shown on its retry. A block is an edit by what it says: one whose body opens
with the SEARCH marker is an edit under any tag. New files are written whole.

---

## 5. From a proposed change to a merged one

A change passes these checks, cheapest first; each can stop it.

1. **A repeat of a standing rejection** (`RejectedProposalLedger`). A proposal identical to one already rejected
   against the same tree is refused without being evaluated again.
2. **Protected paths and declarations** (`ProtectedPaths`, `PreservedMembers`). `bootstrap/protected-paths.txt`
   lists globs the loop may not write, and `members: <glob> [except <names>]` lines: a file whose existing
   declarations are kept as they were adopted, whatever a writer puts there -- new declarations are kept beside
   them, and the names after `except` may be changed.
3. **Package fragmentation** (`PackageFragmentationCheck`). No two files may declare the same top-level type in
   different packages; such a write is refused before it lands.
4. **The compile probe** (`CompileProbeService`). The change is written to `output/` and the target's build command
   runs (`autobuilder.build.*`; `JavacDirectProbe` compiles in-process instead when configured). A change that
   does not compile is rolled back and rejected before any model judges it -- after the deterministic repairs of
   section 6 have had their one attempt. The rejection's diagnostics are classified (section 6) and carried into
   the next evolution prompt.
5. **Evaluation** (`EvaluationCoordinator`). The model scores the change against the subgoal's criteria, shown the
   project's own test run of exactly these files when the operator declared the suite an authority
   (`EvaluationTestEvidence`, `DeclaredTestSuite`).
6. **The heuristics' vote** (`HeuristicNegotiator`). Deterministic heuristics (`analysis.heuristic`) each give an
   opinion with a confidence; a weighted majority (confidence and margin thresholds) can overrule the model, and a
   *defect finding* keeps its rejection whatever else says. There is no single score threshold: acceptance is
   the vote. The score adjustment is pluggable (`autobuilder.heuristic.score-strategy`).
7. **Decisive acceptance by measurement** -- two cases in which a deterministic check outranks the model's
   rejection (neither overrides a defect finding):
   - **the gate that raised the work item passes** on the candidate (T4-CC, `applyOriginatingGateCheck`): for a
     subgoal raised by the package, boot or test gate, that gate is re-run on the staged change; if it passes,
     the change is accepted **and the work item is fulfilled**, its criteria recorded as met on the gate's word
     (`criteriaMetByGate`); if it still fails, the gate's own output replaces the model's reason;
   - **the operator's suite is better with the change** (`applyTestProgressCheck`, `TestRunGate.compareWithTree`):
     the tree's tests did not compile and the candidate's run; or fewer tests fail and none that passed breaks;
     or -- when the tests still do not compile on either side -- fewer test **files** fail to compile and none
     newly does, with the candidate's main code compiling (`compareUncompiledWithTree`). This is what lets a
     change that must touch several classes before anything compiles be kept one class at a time. Every
     comparison is recorded as a `test_delta` event (`measure`: tests or compilation), accepted or not.
8. **Merge** (`IntegrationCoordinator`, `MergeProcessor`). The accepted change stays; it is recorded in the graph. A merge that
   breaks the build afterwards is rolled back (`MergeRollbackService`), and the next prompt says so. After a merge,
   `StructuralTreeRepair` applies the repairs the loop owns for properties of the tree.

### The heuristics

| Heuristic | Opinion |
|---|---|
| `TestRegressionHeuristic` | **defect**: the change makes more of the operator's tests fail than the tree, or its suite does not finish |
| `StagedTestFailureHeuristic` | **defect**: the change's own test classes fail, on a target whose suite is an authority |
| `MergeRegressionHeuristic` | **defect**: the change takes an annotation off a type that had it and puts nothing in its place |
| `ManufacturedDependencyHeuristic` | **defect**: a container-managed component is created with `new` inside another instead of being injected |
| `StoreCoherenceHeuristic` | the same entity stored in two different classes (writes to one are invisible to the other) |
| `CrossFileConsistencyHeuristic` | calls to methods no known project type declares |
| `ScoreRegressionHeuristic` | the evaluator's score dropped sharply against the subgoal's previous one |
| `ProblemReductionHeuristic` | an acceptance with no score gain, no goal progress and no fewer open problems |
| `NoMeaningfulChangeHeuristic` | a high score for no change |
| `StructurallyInsignificantChangeHeuristic` | a high score for structurally insignificant changes |
| `RedundantOutputHeuristic` | output files repeated from the last cycle |
| `SemanticClarityHeuristic` | a modest reward when deletions outweigh additions |
| `PlannerRepetitionHeuristic` | the planner's output repeating within a scope |
| `DeterministicScoreHeuristic` | the deterministic project score (`ScoringService`) when its confidence is high |
| `SubGoalFulfillmentHeuristic` | not a voter: decides after the merge whether the subgoal is fulfilled |

---

## 6. Deterministic repairs

Where a failure has a known shape, the loop repairs it itself instead of spending a model call on it.

**Compile-fix injection** (`core.build.inject`). After a failed compile probe, `CompileFixInjector` classifies the
error and walks the `CompileFixResolver` chain in order; the first `FixProposal` is applied once and re-probed. A
proposal that already failed is not repeated until a file it touches changes (`FixAttemptLedger`). Every injected
change carries its provenance (`InjectorFixRecord`) into the evaluator's and planner's prompts.

| Resolver | Repairs |
|---|---|
| `SymbolImportResolver` | a missing import (and the dependency that provides it) |
| `MisplacedMemberResolver` | a call that named the right member on the wrong type (`ClasspathMemberDeclarationService` finds where it is declared) |
| `DeclaredAccessorResolver` | `getX()` called on a project record that declares `x()` |
| `UnresolvableDependencyResolver` | a declared dependency version that will not resolve |
| `TestDependencyEnsurer` | test sources failing on missing test-framework symbols |
| `BootstrapPomResolver` | sources without a build descriptor: a minimal one derived from the sources |
| `IdiomSkeletonResolver` | a missing class whose name matches a configured idiom (`IdiomSkeletonConfigProperties`) |

Where a fix needs coordinates or versions, **discovery comes before tables**: `PackageDiscoveryService` asks the
project's own observations first (its imports, its resolved classpath through `ProjectClasspathService`, the
dependency-management chain through `BomManagedVersionsService`), then the local artifact repository
(`LocalArtifactRepository`), then a coordinate search index (`CoordinateSearchClient`); `VersionSuitability` picks
which published version to write; `WellKnownPackageRegistry` and the model lookup
(`LlmSymbolImportLookupService`, memoised in `SymbolImportCache`) answer only when discovery abstains.
`BuildToolProbe` runs the build tool's own diagnostics instead of letting the model guess versions.

**Compile blockers** (`build`). When the compile probe rejects a candidate, `BlockerExtractor` classifies
each diagnostic (`DiagnosticClass`: a member or type that does not exist yet, or an author error; `MutationBlocker`
is the structured form) and emits `blocker_extraction_outcome`; the author errors go onto the cycle context and the
next evolution prompt renders them as PREVIOUS COMPILE ERRORS, beside the blocks that read the probe outcome itself
(missing member, missing type). The candidate itself is rejected. (A ledger that kept such candidates and re-staged
them once a later merge declared what they needed was deleted in T5-BU: in 581 runs it never re-staged one.)

**Tree repairs** (`StructuralTreeRepair`), applied at any moment the tree can be wrong, not only after a merge: a
type supplied to a constructor but registered nowhere gets the registration its peers carry
(`InjectedTypeRegistrationRepair`, from `WiringFactsAnalyzer`'s facts); self-authored test sources that cannot be
made to compile, on a goal that never asked for tests, may be removed (`BrokenTestQuarantine`). A missing type that
recurs across subgoals drives a targeted "create it" redirection (`RecurringDefectTracker`).

---

## 7. The completion edge

When every subgoal is accounted for, the goal may close -- only if these pass, each run once per completion
claim, not per cycle:

- **the package gate** (`PackageGate`) -- the project assembles into a startable artifact;
  `PreHaltPackagingCheck` gives a stalling run one chance to become packageable before it halts;
- **the test gate** (`TestRunGate`) -- the project's own test suite passes. A run cut at the timeout is a failure
  that names the test classes that never finished, never a partial pass; tests that do not compile are reported
  with the compiler's errors;
- **the boot gate** (`BootGate`) -- the packaged artifact is started and probed the way its specification says:
  endpoints answered (requests synthesized per criterion by `CriterionProbeSynthesizer`, bodies from the
  artifact's own model and handler declarations by `RequestBodySynthesizer` and `RequestBodyContractQuery`),
  commands run (`CommandExerciseSynthesizer`); dependency-injection wiring is proven resolvable without running
  (`InjectionWiringQuery`);
- **criteria verification** (`CriteriaVerificationService`, `ClosureClaimVerifier`) -- every acceptance criterion
  is confirmed against the current code. **A record answers before a reading, either way:** that the tests pass
  (`TestRunClaims`, from the test run of this exact tree), that nothing outside the intended change was changed
  (`UnchangedClaims`, from the `AdoptionManifest` of an adopted project), and that a named file was changed
  (`ChangeClaims`, which can only contradict). A tree too large for one verification prompt is verified in
  pieces: each criterion with the files it is about shown whole, the rest referenced by outline, and the model
  may ask for a file it needs. A refutation names which criteria failed (`ClaimRefutation`). A work item raised by
  the criteria verifier is discharged only by that verifier.

Gates that fail raise **work items**: subgoals stamped with the gate that raised them. Such an item is closed by
measurement -- by its gate passing (section 5) -- never by a model's score.

`BehaviouralSelfCheck` runs the boot and criterion probes *during* a run, so a run that never reaches the
completion edge is still observed; its findings become work items and stuck observations.

---

## 8. Goals and the specification

`GoalTree` holds the goal tree, changed only through `GoalCommands`: one root (`GOAL`) and its `SUBGOAL`s, each `ACTIVE`, `COMPLETED`,
`GIVEN_UP` or `SUBSUMED`, each subgoal with acceptance criteria. The tree is stored in the graph (`GoalGraphService`)
and mirrored to `meta/GoalStack.json`; every status change is an appended transition, so the history is a fold.

The specification's obligations live in `bootstrap/seed.obligations.txt` (`SeedObligationsFile`): one obligation
per line, generated by the model from the seed when absent (`SeedObligationsGenerator` over `BuiltInSpecificationReader`, enabled by
`autobuilder.obligations.generate`) and used as an input afterwards. Its header carries the seed's hash and the
body's hash, so an operator's hand edit is kept and reported as theirs. Line markers:

- `rule:` -- how the work is done; guides the work, never blocks completion;
- `gate: tests` -- answered by the project's own test run, not by a model reading the source; the line also
  declares the suite an authority for the whole run (`DeclaredTestSuite`);
- `gate: derived-test` -- for a target whose specification tests are withheld: when the root goal is set,
  `DerivedTests` (in the background; closure waits meanwhile) splits each such line into atomic claims with the
  source of each expected outcome (stated / a runtime fact, computed in the test / open: no test), writes one test
  per claim from the wording (the seed, the existing tests, the code's declarations without bodies), and has a
  throwaway implementation of the change written from the same wording, never seeing the tests (`meta/derived-spikes`).
  Three capabilities answer: `BuiltInTestWriter`, `BuiltInTrialImplementer` and, for a corrected text, `BuiltInTestReviewer`;
  `DerivedTests` builds, runs (`BuildBench`) and accepts. A
  claim's test is kept only when it passes on one (measured offline, `scripts/claim_tests/`: no
  wrong test kept; a reading reviewer and a vote did not separate right from wrong). Kept tests live in
  `meta/derived-tests.json`, are frozen (`ProtectedPaths`), written back before every test run, and a line is
  answered by the test gate at closure only when every claim of it was kept; a writer may propose a corrected text,
  accepted only when it keeps the claim's quoted words, passes on a throwaway implementation and passes a reading.
  While any such line is not the gate's, a green suite is not "the objective met by the project's own tests"
  (`ObjectiveMetClosure`).

`ObjectiveCoverage` checks that the obligations still carry the seed's `OBJECTIVE:` sentence.

**Keeping the plan honest:**

- **Required or extra.** `SpecTraceability` classifies each subgoal by whether its criteria trace to the
  specification; extra work cannot become a fatal blocker of the root.
- **Coverage.** `SeedCoverageAnalyzer` reports what the specification asks that the plan does not say (shown to the
  agents); `CoverageRetrospectiveService` re-injects requirements no subgoal ever targeted before the goal may be
  declared exhausted (`POST /autobuilder/coverage-review` runs it on request). `EndpointSurfaceQuery`,
  `CommandSurfaceQuery` and `SpecEndpointBehaviourQuery` answer "what does the specification declare that the
  code does not have yet" as queries over structure, not as model calls.
- **Duplicates.** `GoalConsolidationService` revisits the tree for near-duplicate active goals when the loop
  stagnates or the active-leaf count grows, using the one equivalence reviewer (`GoalAdoptionService`).
- **Earlier work.** `AbandonedGoalQueryService` surfaces given-up clusters and orphaned merged files related to a
  proposed subgoal, so the planner sees prior work before proposing new.

Closure asks whether every obligation the seed states is met (`SeedRequirements`); an obligation no criterion
covers is still asked at the completion edge.

---

## 9. Brakes, halts and rewind

A run ends with `GOAL_FULFILLED`, or the loop stops itself -- an **honest halt** with a named reason, recorded as
the run's `pausedReason` and in the run end report. The brakes:

| Reason | Fires when |
|---|---|
| `root-convergence-stall` | `RootConvergenceTracker`: a stretch of cycles without a subgoal completed with a merge, while `ConvergenceTrend` shows the run has also stopped landing work |
| `exhaustion-runaway`, `root-exhaustion`, `stagnation-runaway` | subgoals keep being given up without a merge, or progress has stagnated past recovery |
| `empty-backlog-injection-limit` | the planner keeps finding nothing left to inject |
| `build-blocked-deadlock` | the build is blocked and no work item can unblock it |
| `planner-output-truncated` | the planner's answer was cut and could not be recovered |
| `null-subgoal-halt` | no current subgoal can be established |
| `llm-circuit-breaker` | the model endpoint kept failing (section 12) |
| `verifier-withdrawn`, `criteria-judge-withdrawn`, `derived-tests-withdrawn` | someone withdrew that capability in the project journal: nothing can be merged, or no goal closed, until it is allowed again; the last only while a requirement marked `gate: derived-test` still waits for its tests |
| `user-pause`, `user-edit` | the operator paused, or changed state by hand |

**Rewind instead of dying** (`RewindPolicy`). At the halt edge, before stopping, a run that is no longer landing
work may return to an earlier checkpoint and take a different path. `CheckpointService` writes the points a run can
return to (references to the per-cycle snapshot and serialised context, plus the in-memory decision state and the
cut point in the goal history); `CheckpointArchive` keeps a source-only copy of each tree so a rewind can reach
past the run that took it; `RewindService` restores, and `StateFingerprintService` recomputes the state's
fingerprint after restoring and compares it with the checkpoint's, so uncaptured state shows up as a mismatch.
Each point names the project journal revision it was taken at (T4-KO). Before anything is written, a restore
refuses a point of another lineage (another project), an incomplete one, one whose goal history or recorded
context is gone, and, once the project has a journal, one whose files are not the ones the journal had
published at that revision. With a journal, the restore goes through it: the point's files return as one
fenced publication (gate `checkpoint-restore`), each goal's journal status returns to the one it had at the
point -- a goal created since is retired as rewound out, a goal fulfilled then is left open for the loop to
confirm again -- and the planner then takes the journal's statuses. `meta/restore-in-progress.json` marks a
restore while it runs; the next tick finishes one the JVM stopped in the middle of.
`BranchExplorer` and `BranchLedger` explore more than one path from the same fork, one after another, and adopt
the branch that achieved most. `POST /autobuilder/rewind` does the same on request.

**What is kept at a halt.** `PreservedArtifactService` copies the newest snapshot that still passes the run's own
verification bar to `meta/preserved-artifact/`, so a run's terminal state includes the best state it had, not the
last one touched (`EntryPointScan` records per snapshot whether an entry point exists). `RunEndReportService`
writes a machine-readable self-description once per pause; a resumed run reads its parent's diagnosis in its first
prompts.

---

## 10. Starting and resuming a run

**Two contexts** (`home`, T4-ED). `AutobuilderApplication.main` opens the home context
(`home.HomeApplication`, profile `home`, port `autobuilder.home.port`, default 8080): only the web stack, nothing
scanned, no loop, graph, database or project. It owns a `ProjectLauncher`, which starts the run context --
`AutobuilderApplication`, exactly as a JVM has always been booted on a target -- on a chosen project, on a worker
thread, one run at a time. A project named at startup (`--file.base-path`, a system property, or `FILE_BASE_PATH`)
is started through the same `ProjectLauncher.start`; the choice's project, mode and profiles replace the startup
arguments' own and the rest pass through, so scripted runs are unchanged. A fast-forwarded run that fails to start
ends the JVM; a home port already in use does not stop a scripted run. There is no default project: `FileService`
refuses a blank `file.base-path`. Logging follows a system property the launcher sets (`ProjectLauncher.LOG_ROOT`,
read by `logback-spring.xml`) -- `~/.autobuilder/home/logs` while no project is bound, the project's `logs/` once a run starts (logging is
released so the run context configures it again). Why two contexts rather than beans that attach late: fourteen
beans take the project path at construction, five startup hooks read the project, the log location is fixed when
logging starts, and about half the components keep state in fields.

`StartMode` names the four ways a run can begin; `autobuilder.start.mode` chooses one and `StartModeService`
checks it against what is actually in `output/` before anything is touched:

| Mode | What it does | Refused when |
|---|---|---|
| `NEW_PROJECT` | clears `output/` and seeds the goal from `bootstrap/seed.txt` | there is no seed; or `output/` holds code the loop did not write (unless `autobuilder.start.confirm-discard-foreign-tree`) |
| `CONTINUE_LINEAGE` | continues the project exactly as it was left: the point it stands at (tree, goals, inputs, the loop's decisions, the carried context) restored in total through the rewind; a person's stop is lifted, a halt the loop reached stays | `output/` is empty |
| `ADOPT_PROJECT` | works on a codebase as it is: nothing cleared, nothing seeded; the loop waits for a goal (`POST /autobuilder/goal`) | `output/` is empty |
| `ASK` | touches nothing and waits | always -- it is a resting state |

`TargetCatalog` lists the targets under the targets directory and which modes each supports (`GET
/autobuilder/targets`). An adopted project gets an `AdoptionManifest` (the digest of every file as adopted), which
is what lets "nothing else was changed" be proven rather than read. `GET /autobuilder/cold-read` (`ColdReadService`,
`ColdRead`) gives a factual account of an adopted tree from its own evidence before a goal is given.

Each boot mints a run id and inherits or mints a lineage id (`RunIdentityService`, `meta/run-identity.json`);
every graph write carries both.

**Merging lineages** (`core.merge`). Two lineages that grew one adopted project in different directions can be
combined into a child: `LineageTestMerge` merges test layers over identical library code, member by member;
`LineageCodeMerge` merges differing library code three-way against the tree both started from, with the
declaration as the unit (`scripts/merge_lineages.sh`).

**Bringing a project in** (`core.merge.ProjectInput`, `ProjectInputService`, `POST /autobuilder/inputs`): one project joins the project the application is working on, as one operation over code, goal tree, criteria and graph, under the lock a cycle holds, so a stopped project and a running one between cycles are the same call. Every import lands PENDING (T4-EG): the loop holds while one waits, it counts for nothing in the specification and the requirements, and `POST /autobuilder/inputs/{id}/keep` -- refused while one of its conflicts is open -- makes it part of the project; cancelling (`POST /autobuilder/inputs/{id}/cancel`, a pending import only -- a kept one is the project and is refused) leaves nothing. The project's specification is `meta/specification.txt`, written whenever what the project consists of changes (the seed while it is nothing more), as one plain text; the requirements are read from every kept input's obligations file as one list, with no reader able to tell which input a line came from. The input is recorded in the ledger (`goal.purpose`); its code merges three-way with a common base and is placed beside the receiving code without one (nothing of the receiving project moves); at keep (T4-EG) its intent becomes a goal under the root and a finished root reopens, and its own goals join the project's one tree (`GoalUnifier`): its root is not copied (its met criteria are banked on the intent goal), each goal below is matched against the project's -- same text, then criteria that largely agree, then the model on the closest few -- and a match gains the met criteria it lacks; an unmatched goal is added under its parent's counterpart (or the intent goal) with a fresh id, COMPLETED when the merged code meets it; goals the input had given up are not brought; every goal added or unified gets an `(:Input)-[:BROUGHT {how}]->(:Goal)` edge, provenance only; nothing lands while the import is pending; its obligations join the requirements at the seed's authority, under `meta/inputs/<id>/`, with its tests and its existing declarations protected while it is pending (kept, its code and tests are the project's to change like any other); each carried criterion is answered once against the merged tree, structure first, and what fails stays on the intent's goal as work. To bring a project into a finished one: boot with `--autobuilder.start.mode=ASK`, post the input, then `POST /autobuilder/start?mode=ADOPT_PROJECT` (`CONTINUE_LINEAGE` restores the preserved artifact over `output/`). Each input type is compared with what deals with the same thing in the receiving project (`InputComparison`): a difference the intent settles is a correction, which replaces the rule it changes; one nothing settles is a conflict, as is a carried claim that cannot be true here and a file both projects have. A conflict is held, leaves the rest landed, keeps the import from being kept until it is decided, and is decided through `POST /autobuilder/inputs/conflicts/{id}` (`GET /autobuilder/inputs/conflicts` lists them): for `input`, for `receiving`, or `own` with the operator's `resolution` (T4-ED) -- a rule difference takes the resolution as its rule, replacing the receiving one, and it becomes work; a file both have keeps the receiving file and merging the held copy becomes work; a claim stays out and the resolution is the requirement in its place. `GET /autobuilder/inputs/conflicts/{id}/options` asks the model (`InputComparison.options`) for two to four resolutions, each with its effect, at most one marked recommended with a one-line reason -- advice, nothing decided. Every input is recorded with an open `import` event until it is kept (`POST /autobuilder/inputs/{id}/keep`) or cancelled; `GET /autobuilder/inputs/imports` lists every project input not cancelled, kept or pending, and `GET /autobuilder/inputs/pending` lists the pending ones with their new files, files both have, rules that differ and claims. The same tree (by its digest) is refused while an earlier input of it is still in. While an input lands, `GET /autobuilder/inputs/progress` names its step (`ProjectInputService.STEPS`) and, in the slow ones, how far through it is. Events live beside the inputs in the ledger. `POST /autobuilder/inputs/{id}/cancel` cancels a PENDING input: its files leave, its goals are subsumed, the ledger keeps the record (a `withdrawal` event); nothing was built on it, since the loop holds while it waits. A kept input is refused (T4-EG): it is the project, and going back to before it is a rewind.

A NEW project (a held application on an empty target, its goal set with `POST /autobuilder/goal`) takes the same operation, once per input: each lands as a module under its artifact id with its own build, as a goal of its own under the root, and is compared with what the earlier ones brought. `scripts/bring_inputs.py` posts a plan of inputs, applies scripted decisions and releases the run; the merge canvas's bridge writes such a plan.

What two projects share is matched by `ProjectMatcher` and `ProjectMatchService` (`POST /autobuilder/match-projects`):
structure first -- top-level types by public surface (each type's own name read as "self"), one operation name on two
types, criteria by text -- and a model only for the pairs structure leaves open, each verdict (same / related /
different) with a proposed action (unify / adapt one / keep both) and who gave it, written to `MATCHES.json` and
`MATCHES.tsv`. Neither project is changed; the list is for the operator to confirm and for an integration goal to work
from.

---

## 11. The stuck layer

`core.stuck` is the one home for "the loop is not getting anywhere". Detectors only report what they see as a
`StuckObservation` (`source`, `signature`, the subgoal, the cycle). The `StuckLedger` remembers, per signature, how
often it occurred, which question is next, every question asked with the authority that answered, and whether
the signature came back after an answer. `StuckLayer` asks the due questions while the next evolution prompt is
built, so the answer is in the move it is about.

| Source | Reported by | Becomes a question |
|---|---|---|
| `BUILD` | `GrindDetector` -- the same build failure | at its third cycle |
| `PROTECTED_WRITE` | a refused write to a protected path | at its third cycle |
| `CLOSURE_REFUSAL` | the closure gate refusing on the same grounds | at its third cycle |
| `TEST_FAILURES` | `TestRunGate` -- the same failing tests | once persistent by `Recurrence` (ratios over the run) |
| `BOOT` | `BehaviouralSelfCheck` -- the same boot defect | once persistent by `Recurrence` |
| `FLAT_ROOT`, `EXHAUSTION` | the root not moving; subgoals given up without a merge | at once (no question; the operator's) |

Build, write and closure failures belong to one attempt and recur only when a new attempt makes them, so they are
counted in cycles; test and boot failures persist by themselves, so they are judged by `Recurrence` (a share of
observations since the first sighting, spanning a share of the run).

The questions, each answered by an authority, structure first:

- **BUILD**: what the code declares for the name the failure is about (`StuckQuestions`: members, constructors,
  overloads, where a symbol is declared -- in the sources, the JDK and the project's dependency jars through
  `ProjectTypeAuthority`; a class looked for in a package that does not declare it is answered with where it is,
  or the package's classes that look like it); what the failing line constructs; the declaring file whole; and
  last, an **observation** -- `TerminalAgent`, which runs read-only commands in a copy of the tree (`ReadOnlyCopy`:
  an allow-list, no shell, compile but never execute; exchanges recorded by `TerminalAgentRecorder`).
- **TEST_FAILURES**: **what the failing test's call executed** (`ExecutionTrace`): the first failing test the
  observation names is run again in a copy of the tree under the JDK debugger (JDI), and every call into the
  project's own `src/main/java` types is reported with its arguments, its result, the line it returned at and the
  values in scope there; bounded by `autobuilder.stuck.execution-trace.budget-ms`. (Tracing every failing test in
  parallel was tried on 2026-10-07/08 and rolled back: the traces reached the model and no traced test passed
  more often.) Maven projects only; switch `autobuilder.stuck.execution-trace.enabled`.
- **PROTECTED_WRITE**: what the protected file says.
- **CLOSURE_REFUSAL**: which requirement keeps closure refused; and, when the refusal comes back after that,
  **what the lines it is about say** (`EvidenceReader`): a model probes the project's files for the places the
  refusal's statement names (`LogInvestigator`), and the lines at the places it cites are read from the files and
  set beside the statement in the next prompt. Only the lines go into the prompt; the model's own sentence about
  them is kept in the `refusal_evidence_read` event for the operator, and a place no file holds is dropped. This
  is what tells work that is still wrong from a check reading right work differently. Switch
  `autobuilder.stuck.evidence-read.enabled`.

A signature that comes back after its answer moves to the next question. When no question is left, the layer
asks the operator for a **diagnosis** (a `diagnosis_request` event and log line, with every question asked and its
answer). The loop itself never acts on a model's reading of a stuck case: every move it takes comes from a fact.

**A closure refusal that comes back with no question left pauses the run** (pause reason
`diagnosis-request-unresolved`, switch `autobuilder.stuck.pause-on-unresolved-refusal`): the log states what was
asked and what was read, the ledger keeps it. Only closure refusals: over the archive on 2026-11-12, 10 of 14
closure-refusal requests were followed by the same refusal again and none of those runs closed, while runs with
a request about failing tests did reach their goal after the failure had come back. Every other source keeps
cycling after its request.

**Across runs** (`StuckPriors`, `Neo4jStuckPriors`): how each signature ended is kept in the graph under the task
(the SHA-256 of the seed); a signature that earlier runs of the same task noticed is asked about at its first
sighting here, starting with the question that ended it there.

---

## 12. The model client

All model calls go through `LLMClient` (`client` package), one chokepoint:

- **Budgets.** `PromptTokenBudget` -- the deployed context window minus the response reserve -- bounds every prompt
  block; a block that does not fit is left out whole and counted, never cut.
- **Output bounds** (`OutputBounds`). Every call carries `max_tokens`, learned per role: it starts at the response
  reserve, grows by half a reserve when a clean answer was cut by it, and halves after a *runaway* -- an answer
  cut by the cap whose last 60 lines are at least 80% lines it already wrote -- but never below the reserve nor
  below the role's longest answer that ended by itself, and never above the room the prompt leaves in the
  context. An answer that filled the context is asked again for less. A runaway is never retried identically (at
  temperature 0 it would repeat): it is retried with a frequency penalty, then at temperature 0.4, keeping the cap
  it ran into. The read timeout follows the cap at the run's observed pace. Switch:
  `llm.api.output-bounds.enabled`.
- **The circuit breaker** (`LlmCircuitBreaker`). Repeated failures open it for an escalating cool-down; while open,
  calls fail fast instead of piling onto a saturated endpoint.
- **Record and replay** (`LlmExchangeRecorder`). A run's answers can be recorded and replayed by prompt digest,
  so a recorded state can be re-run without the model.
- `LlmCallContext` carries the calling role and cycle into the trace; every call is an `llm_call` event with its
  prompt and completion tokens and its duration.

---

## 13. The graph, the trace and what a run keeps

Neo4j (`spring.data.neo4j.*`) holds the orchestration history: each agent's actions and their artifacts, goals,
evolution attempts, evaluation results with every heuristic's opinion and every criterion's result, merges,
checkpoints, stuck outcomes, terminal-agent exchanges. Every node carries
`runId` and `lineageId`. Reads that span runs are declared with `@HistoryRead` (how far back they read, and whether
the answer may decide anything alone); a contract test fails the build for an undeclared read.
`OrchestrationSnapshotService` renders a structured snapshot of recent graph state; `DiagnosticScanService` scans
the graph for known failure patterns; `GraphQueryService` answers the explorer's queries.

`BehaviourLogger` writes every behaviour event (`BehaviourEvent`, one record type per event) to
`logs/behaviour.ndjson` and streams it on `GET /events/behaviour`. A question an agent asked of its run is a
`log_question_asked` event: the question, every probe in order, the answer and how long it took. Readouts summarise a run's shape as it goes:
`CriteriaExecutabilityReadout` (how much of the run is verifiable at all), `SignalLifetimeTracker`.
`scripts/run_profile.py` compares a finished run's shape with healthy runs from a curated baseline.

`RetentionPolicy` prunes logs, snapshots, mutations and responses under the target by age and size, always keeping
the most recent entries, and never while a cycle runs (`RetentionConfigProperties`).

---

## 14. The REST surface and the browser pages

The run's own surface is under `/autobuilder`, one controller per group of endpoints, each over the service that owns
the group and holding no logic of its own (T4-ML; `docs/architecture-reconciliation.md`, sections 3a and 3b, has the
whole map and the services' ownership contracts). `StatusController`: `status`, `start-state`, `targets`, `usage`,
`live`. `RunController`: `start`, `goal`, `cycle`, `evolve`, `pause`, `resume`, `reset`, `bootstrap`,
`coverage-review` (POST); `PUT /autobuilder/signals/{name}` and `DELETE /autobuilder/signals/{name}` (the operator's
poke, section 2). `RecoveryController`: `checkpoints`, `rewind`. `InputController`: `/autobuilder/inputs` and its
conflicts. `CapabilityImportController`: `/autobuilder/capability-imports`. `IntegrationController`:
`/autobuilder/merge-sessions`, `/autobuilder/match-projects`. `UnderstandingController`: `/autobuilder/cold-read`,
`/autobuilder/reverse-engineering`. `ServicesController`: `/autobuilder/services`. `ProposalController`:
`/autobuilder/propose`. `GoalExplorerController` (`/autobuilder/goals/...`): the goal tree and its live stream, a goal's criteria,
cycles and synergies; editing criteria (add, change, delete, mark met), pinning, injecting a subgoal, forcing a
goal given up, reactivating it. `GraphExplorerController` (`/autobuilder/graph/...`): overview, nodes, neighbours,
a goal's activity. `BehaviourEventController` and `EventController` (`/events/...`): live and recent events.
`FileController` (`/files/...`): reading, listing, writing and uploading files of the target.
`TtsController` (`/tts/synthesize`, through `TtsService`): narration, spoken in-process.
`CapabilityController` (`/autobuilder/capabilities`, T4-MO): `GET` lists the capabilities folder
(`autobuilder.kernel.capability-execution.directory`, default `~/.autobuilder/capabilities`) and every provider
version the project journal holds, with its status and, for a proposed one, its provenance;
`POST /autobuilder/capabilities/proposals?jar=<name>&proposedBy=<who>` proposes the candidate providers in one of
the folder's jars; `POST /autobuilder/capabilities/proposals/installed?capability=<namespace:name>&proposedBy=<who>`
proposes a provider the application carries itself (pinned to its class bytes, the class named in its provenance),
which from there is governed like a jar's. The one there is now is `ReasoningEvolution`
(`autobuilder:evolution-reasoning`, T4-MO slice 4): the built-in's evolution, same prompts, checks and parser, with
the model asked at `reasoning-evolution.effort` (default `medium`) -- the same loaded model, the effort sent per
request. Its version is derived from its class, the built-in's version and the effort, so a new build of either or
another effort needs a new certificate. `reasoning-evolution.enabled: false` leaves it out of the application:
never asked, even when promoted. `ProviderJars` loads each jar in a class loader of its own that sees only the JDK and the
capability contract (`capability.api`, `kernel.domain`) -- a separation, not a sandbox: the provider runs in the
host's JVM. A proposal registers each provider in the journal as the proposer's candidate, pinned to the jar's
digest and its descriptor, with its provenance (jar, digest, the jar manifest's `Autobuilder-Source-Revision`,
proposer, time) as `capability-provenance` evidence. A provider in the host's own namespace (`autobuilder`) or a
version already registered is refused. Registration selects nothing: certification and promotion by other actors
come after it.
`POST /autobuilder/capabilities/certifications?capability=<namespace:name@version>&tasks=<n>` starts the certifier
(`CapabilityCertifier`, an actor of its own) in the background; the listing shows it running and its last report.
It checks the provider (a loaded jar's or the application's) against its registration and the candidate contract, then replays the newest recorded tasks
(`CandidateTasks`: each request the loop made, kept under `meta/capability-tasks/` with the journal revision whose
files it saw) that carry the built-in's evaluation, each in a scratch copy: an answer must stay inside the
configured write scope, an answer that changes nothing does not count, and no call may fail or time out. An answer
that compiles with the configured command goes to the loop's evaluator (`EvaluationHost`, with the diff the loop's
`ProjectDiffService` takes between scratch trees under `meta/capability-certification/`). The built-in is then
replayed on the same tasks the same way, and the evaluator must accept the provider's answers at least once and at
least as often as the built-in's replayed ones: a replay lacks run state the run had (measured 2026-12-14, the
built-in replayed reached 2 of the 5 its recorded verdicts accepted), so a replay is compared with a replay. The
run's recorded verdicts stay in the report as context. Default 10 tasks. Passing, it submits the certificate
itself with the report as evidence; otherwise the refusal and its report are recorded. Promotion stays the
operator's.
`POST /autobuilder/capabilities/promotions`, `/withdrawals`, `/revocations` and `/rollbacks`, each with
`capability=<namespace:name@version>&reason=<why>`, are the operator's decisions; a refusal names why (no valid
certificate, not possible in the version's status, not the operator's to decide).

`GET /autobuilder/live` (`BehaviourLogger.live()`): the session's counts (cycles, merges, rejections, refused closures), the current subgoal, the latest 50 notable events newest first, and the closure refusal that recurred most -- relayed as `/home/run/live`; `GET /autobuilder/live/events?before=<instant>` (`BehaviourHistory`) reads older ones back from the run's `logs/behaviour.ndjson`, worded by the same `BehaviourLogger.row`, relayed as `/home/run/live/events`.
`HomeController` (home context only): `GET /` (redirects to `home.html`), `GET /home/state`, `GET /home/projects`,
`POST /home/projects` (a new project from a specification, or with `from` a copy of another project's
`bootstrap/`), `POST /home/import` (a codebase on this machine -- or, with `from`, a project here's `output/` -- copied into a new project's `output/` by `home.ProjectImport`,
for an `ADOPT_PROJECT` start), `GET /home/run/cold-read` and `POST /home/run/goal` (relayed to the run context's
own `/autobuilder/cold-read` and `/autobuilder/goal`, so their rules stay in one place; the launcher reports an
adopted run that has no goal yet as `waitingForGoal`), `POST /home/integrate` and `POST /home/extend`, followed on `GET /home/integrate` (`home.IntegrationJob`: projects
brought into a new project toward a goal, or one input -- a project here or a directory -- into an existing one; unless
the receiving project's loop is already going it is started held in `ASK`; the goal is set for a new one; each input is
posted to `/autobuilder/inputs` with its intent; a held run is released in `ADOPT_PROJECT` once no conflict is open,
a running one takes its inputs between cycles; the steps `scripts/bring_inputs.py` takes from the shell, run as a job
because each input can take minutes), `GET /home/run/conflicts`, `POST /home/run/conflicts/{id}`,
`POST /home/integrate/release`, `POST /home/stop` (the run's own `user-pause`, sent in the background), `POST /home/start`, `POST /home/return` (closes a run whose loop has ended; the launcher reports
such a run as `ENDED`, from `RunCoordinator.haltReason`, and never closes it on its own).

Pages under `autobuilder-application/src/main/resources/static`: `home.html` (the home screen, served by the home context), `start.html` (choosing a start mode and a target), `goals.html` (the goal
tree, live, narrated), `graph.html` and `graph-explorer.html` (the graph). Swagger UI: `/swagger-ui/index.html`.

---

## 15. Profiles and configuration

| Profile | Bootstrap | Scheduler | Notes |
|---|---|---|---|
| (default) | off | off | |
| `test` | off | off | for the test suite |
| `dev-local` | on | off | cycles on request; obligations generated |
| `dev-auto` | on | on | the autonomous loop |
| `fast` | -- | -- | combine with another profile; only trims waiting (`inter-cycle-delay-ms: 1`) |
| `home` | -- | -- | the home context only (section 10); sets its port |

Every configuration key the code reads, with its default and the class reading it, is listed in
[configuration.md](configuration.md), generated from the code by `scripts/doc_config_reference.py`.

---

## 16. Tests and the measurement apparatus

- **Unit tests** use JUnit 5, Mockito and AssertJ without a Spring context; tests that need Neo4j use
  Testcontainers. `mvn test` runs the suite; `-Dtest=Class#method` one test. Tests that start real processes (a
  debugger trace, for example) run only with their switch (`-Dexecution.trace.live=true`). The suite also runs the
  Python tests of `scripts/` and `observatory/` (`python3 -m unittest discover`, from `autobuilder-kernel/src/test/java/com/walpro/autobuilder/tooling/PythonTestsTest.java`), with
  `AUTOBUILDER_SUITE=1` so that a test reading the live memory index skips; those run by hand.
- **Toy cases** are versioned targets under `data/<name>/bootstrap/` (`scripts/toycase_version.py`), each with a
  yardstick script that scores a run's artifact against its specification without trusting the loop's own
  verdict (the last line `SMOKE: <passed>/<total>`). A score is a chain of checks, not a set of independent
  measurements: compare the failing check sets, never only the totals.
- **The ticket ladder** (T6-T): toy cases cut from Autobuilder's own history. `scripts/ladder_harvest.py` lists past
  commits by how many classes they changed (the bands); `scripts/ladder_case.py` turns one into a case -- the
  changed classes and everything they reach, as they were before the commit, the test helpers their tests reach,
  the commit's own tests as the specification, and the commit message as the ticket. `scripts/prepare_module_change.sh`
  prepares its pristine tree and `scripts/smoke_ladder_case.sh` scores it.
- **Runs** are driven by `scripts/preflight.sh` (build, launch, archive, score) and cut early by
  `scripts/early_stop.sh` when the score stops moving; every run is archived with its logs, goal state, artifact and
  summary. For an adopted target preflight posts `bootstrap/seed.txt` through `scripts/post_adopted_goal.sh` itself
  (`PREFLIGHT_GOAL_BY_OPERATOR=1` to post by hand) and ends a run still waiting for a goal that cannot come as
  `waiting-for-goal`.
- **Replay** instead of new runs where possible: a recorded run's model answers can be replayed
  (`LlmExchangeRecorder`), a run's tree frozen and a cycle's input replayed (`scripts/freeze_scenario.sh`), and the
  archive re-read for one decision (for example `scripts/test_delta_replay.py`, `scripts/closure_replay_prep.py`).
- `scripts/doc_check.py` checks that every class, configuration key, script and endpoint these documents name
  still exists.

---

## 17. Design rules the code follows

These are why the mechanisms above look the way they do.

- **A fact before a reading.** Where a record, a structure query or a measurement can answer a question, it answers
  it, and its answer stands over a model's reading either way (`TestRunClaims`, `UnchangedClaims`, decisive gate
  acceptance, the stuck layer's authorities).
- **Derive, do not store, what can be derived.** Verdicts that can go stale are computed where they are read
  (`DerivedFacts`); what is stored is history -- what was tried, what happened, how it ended.
- **Relative thresholds.** Limits come from the run's own environment -- shares of the run (`Recurrence`), the
  run's own rate (`ConvergenceTrend`), the suite's own duration, the memory available now -- not from constants.
- **One invariant, one home.** "Stuck", "duplicate goal", "protected", "what a type declares" each have one class
  every consumer asks.
- **Discovery before tables.** Ecosystem knowledge comes from the project's own build and classpath first; tables
  are a fallback, and framework names stay out of framework code.
- **Local model.** Everything is built for a local model: timeouts, output bounds and prompt budgets adapt to the
  endpoint that is actually deployed.

---

## 18. Autobuilder's own tickets and their review

After a run, `ProposeStep` (switched by `autobuilder.propose.at-run-end`) reads the run's digest (`RunDigest`) and
Autobuilder's roadmap index (`RoadmapIndex`, from `autobuilder.propose.roadmap`), asks `TicketDrafter` for drafts of
what the run showed to be missing or wrong, and has `DraftChecker` check each against the run's own sources. A kept
draft is investigated (`TicketInvestigator`: where in Autobuilder's code it comes from and why) and acted on by
`TicketActions` through `RoadmapWriter`: a ticket filed, evidence appended to an existing one, or the draft left a
proposal. Every step is an entry in a `DecisionRecord`: the project's (`data/<p>/meta/decisions.ndjson`) for the
drafts, Autobuilder's own beside the roadmap (`.claude-memory/decisions.ndjson`) for what it did to its tickets. An
entry says what was decided, why, and what it read.

Nothing waits for a review, but each decision can be reviewed after the fact: AGREE, DISAGREE or QUESTION with a
reason, appended beside it (`decision-reviews.ndjson`; `scripts/review_decisions.py` from a terminal, the
Observatory's "Own decisions" view from a browser). `TicketActions.followReviews` carries a review out: an AGREE or
QUESTION is added to the ticket as a note -- on a draft, to each open ticket the review's reason names (T6-Y), nothing
when it names none; a DISAGREE retracts a ticket Autobuilder created, re-opens one it closed,
withdraws a note it appended, or has a draft looked into again. Each such step is itself an entry naming the review
it follows, so no review is carried out twice. Reviews are carried out at a run's proposal step, by
`POST /autobuilder/propose/reviews` on a run context, or offline by `ProposeCommand <project> --follow-reviews`
(`-` as the project: only the reviews of Autobuilder's own roadmap decisions). The Observatory starts the offline
command itself after each review it appends, one at a time and never while a run is live. `ProposeCommand - --finding
<file>` hands Autobuilder an operator's finding to investigate the same way.

A Claude session may write a recommendation beside an open decision (`process/reviews/recommendations.ndjson`); the
operator confirms or changes it, and only then is it a review. The operator can ask for one from the Observatory (a
nudge, `process/reviews/nudges.ndjson`); sessions are told of waiting nudges at their start and watch for new ones
with `scripts/nudges.py`. That part is how the people working on Autobuilder review it, not part of what Autobuilder
does. Using the Observatory for all this is described in [observatory.md](observatory.md).
