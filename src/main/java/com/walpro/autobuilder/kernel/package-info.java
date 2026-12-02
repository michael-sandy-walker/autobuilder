/**
 * Prototype for governing changes to Autobuilder's authoritative state. The
 * scheduler, signal ranking, LLM calls, builds and filesystem operations belong
 * to orchestration and capability execution. Their outputs can become command
 * inputs after an adapter assigns domain identities and captures provenance.
 *
 * <h2>Command path</h2>
 * <p>A future submission service should load one
 * {@link com.walpro.autobuilder.kernel.state.KernelSnapshot}, establish runtime
 * authority, and check permissions, mandatory invariants and applicable policies
 * before dispatching to a fixed registry of typed handlers. A handler decides
 * the requested transition against that snapshot. Rejections carry violations.
 * Accepted decisions carry event payloads for the journal to append atomically
 * using the command ID and expected revision. Committed events would drive
 * state updates. An acceptance in memory alone grants no permission to write.
 *
 * <p>The prototype includes pieces of that path, including goal creation and
 * mutation acceptance handlers, a base-version invariant and a goal completion
 * evaluator. Dispatch, event reduction, durable persistence and the remaining
 * command flows still need wiring. Event records document the intended
 * vocabulary and may exist before their commands and handlers.
 *
 * <h2>Legacy refactoring boundaries</h2>
 * <ul>
 *   <li>Keep agent selection in {@code AdaptiveExecutionEngine}. Adapt planning
 *       proposals from {@code PlannerAgent} and lifecycle operations in
 *       {@code GoalPlannerService} into explicit goal commands. Preserve the
 *       legacy rules for subgoal ordering and promotion when deciding which
 *       goal to work on next. Goal fulfillment requires trusted criterion
 *       assessments and completion of required subgoals and pending integrations.</li>
 *   <li>Translate {@code EvolutionAgent} output into a mutation proposal tied to
 *       its goal, attempt and artifact versions. Feed build results, LLM
 *       assessments and heuristic findings from the evaluation path into
 *       evidence and policy decisions. Acceptance must identify the exact
 *       proposal and cite the evidence used to authorize it.</li>
 *   <li>Adapt {@code MergeAgent} as an integration worker. In the intended
 *       flow, recheck base versions and commit reservations before touching
 *       authoritative artifacts. Enforce fencing at the write boundary, then
 *       submit a receipt for independent validation. If the merge produces
 *       different content, evaluate and authorize it before publication.</li>
 *   <li>Keep capability execution separate from registration, certification and
 *       promotion. New implementations can produce results through versioned
 *       contracts while authoritative command handlers remain under kernel control.</li>
 * </ul>
 *
 * <h2>Prototype seams</h2>
 * <p>The design uses a typed ID for stable identity, a domain version for a
 * particular revision, and a domain reference for the pair. A semantic type
 * describes the kind and schema of a value. A content reference points to
 * payload bytes. {@code CapabilityType} implements {@code TypeReference}
 * directly, while several other semantic types still wrap it.
 *
 * <p>Reconcile {@code VersionId} with {@code ArtifactVersion} and the older
 * mutation-local {@code ArtifactChange} with the artifact-owned
 * {@code ArtifactChangeSet} when connecting their consumers. The
 * {@code CreateGoalHandler} signature also needs to align with
 * {@code CommandHandler}. These seams describe work still needed before the
 * prototype can become the legacy system's source of authority.
 *
 * @see <a href="https://chatgpt.com/share/6b107ab7-03dc-83eb-b1c2-551d0cb04bc6">Modular architecture design discussion</a>
 */
package com.walpro.autobuilder.kernel;
