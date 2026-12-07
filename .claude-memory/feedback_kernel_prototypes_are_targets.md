---
name: feedback-kernel-prototypes-are-targets
description: 2026-12-06 the user: unused kernel prototype types (events, contracts) are migration targets for T4-M work; keep them, move live behaviour onto them, delete the superseded legacy path instead. 2026-12-07: a prototype path with no user yet (installed candidate providers) has a PLANNED user -- never argue it away as overhead.
metadata:
  type: feedback
---

On 2026-12-06 I deleted 27 kernel prototype types that nothing referenced (commit 87a95182: events like GoalCancelled and PolicyRegistered, ContractRevision, ContractType, GoalLifecycle, ArtifactStore). The user questioned it (relayed by Codex, then confirmed to me: "Yes, I did want the prototypes kept as targets for later work"). Codex restored them in 0e3a8d2f and mapped each to its owning T4-M ticket in docs/refactoring-plan.md.

**Why:** the kernel prototypes are the target design; "unused" means "not migrated yet", not "dead". The per-slice removal rule applies to the legacy side.

**How to apply:** in T4-M work, never delete a kernel prototype type because nothing references it. When two contracts overlap, move live callers onto the prototype and remove the legacy one (as Codex did: callers moved onto ArtifactStore, ContentStore removed, e91544ef). An audit of unreachable kernel types is documentation for the cutover map, not a deletion list. See [[project-codex-coordination]], [[feedback-readable-code-over-machinery]].

2026-12-07 (T4-ME, evolution role): I found no installed `CandidateCapability` provider exists (only a test's) and proposed dropping the built-in's move onto the provider path as "machinery without a reader". The user: "I said unused kernel prototypes are migration targets and that's where we should head. Instead of saying 'no installed provider is there', I should have said 'let's make an installed provider in the future'." So a prototype path whose user is not built yet has a planned user; "no reader today" is not a reason to stop moving onto it. Say what is missing as future work ("an installed provider is still to be made"), not as a case against the target. [[feedback-readable-code-over-machinery]] still governs HOW a slice is written, not WHETHER to migrate.
