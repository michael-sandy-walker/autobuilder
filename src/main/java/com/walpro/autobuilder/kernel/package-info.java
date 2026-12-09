/**
 * Prototype for governing changes to Autobuilder's authoritative state. The
 * scheduler, signal ranking, LLM calls, builds and filesystem operations belong
 * to orchestration and capability execution. Their outputs can become command
 * inputs after an adapter assigns domain identities and captures provenance.
 *
 * <h2>Command path</h2>
 * <p>The submission service loads one
 * {@link com.walpro.autobuilder.kernel.state.KernelSnapshot}, establishes runtime
 * authority, and checks permissions, mandatory invariants and applicable policies
 * before dispatching to a fixed registry of typed handlers. A handler decides
 * the requested transition against that snapshot. Rejections carry violations.
 * Accepted decisions carry event payloads for the journal to append atomically
 * using the command ID and expected revision. The state repository replays
 * committed changes synchronously from a fixed revision-zero seed. An
 * acceptance in memory alone grants no permission to write.
 *
 * <p>The executable paths cover goal creation, mutation proposal and mutation
 * acceptance, and reservations for independently evaluated integration
 * proposals. Verified receipts publish the exact reserved revisions.
 * An uncertain write holds its reservations until a verifier confirms
 * baseline recovery and that previous writers have been fenced out.
 * The file journal and reducer support the events emitted by
 * these handlers. Other event records describe future command flows.
 *
 * <h2>Legacy refactoring boundaries</h2>
 * <p>Enable passive evolution capture with
 * {@code autobuilder.kernel.shadow-enabled=true}. Each successful capture
 * records an observation and content blobs under {@code meta/kernel-shadow}
 * in the selected project. Project identity is scoped to its canonical root
 * and legacy baselines are reconstructed from observed output bytes.
 * The evaluation observer records the compile report, model opinion,
 * heuristic opinions and legacy verdict when the initial candidate, staged
 * output and evaluation diff agree. Failed first probes can be recorded
 * when the candidate was matched before the build and its rollback.
 * These records are observations for
 * comparison, with no authority over the legacy decision. A separate
 * journal runs the kernel's proposal and acceptance handlers against each
 * matched observation. The initial comparison checks for a successful
 * probe, a positive model opinion and the absence of a structural defect
 * veto. Disagreements are recorded alongside the observation.
 * Merge observations separately record contributing legacy cycles,
 * synthesized bytes at the build boundary, and any changes remaining after
 * the legacy gate and rollback. A staged record can exist without an outcome
 * if the run stopped before observation finished.
 *
 * <ul>
 *   <li>Keep agent selection in the execution strategy ({@code AdaptiveExecutionStrategy} by default). Adapt planning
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
 * <h2>Domain conventions</h2>
 * <p>A typed ID represents stable identity. A domain version identifies a
 * particular revision, and a domain reference combines the two. A semantic
 * type implements {@code TypeReference} and identifies the kind and schema of
 * a value. A content reference points to payload bytes.
 *
 * <p>Mutation proposals use the artifact-owned {@code ArtifactChangeSet}.
 * Creation requires a new artifact identity. Modification and deletion
 * require a current base revision. The intended integration flow checks these conditions again
 * before writing because the artifact state can advance after acceptance.
 *
 * @see <a href="https://chatgpt.com/share/6b107ab7-03dc-83eb-b1c2-551d0cb04bc6">Modular architecture design discussion</a>
 */
package com.walpro.autobuilder.kernel;
