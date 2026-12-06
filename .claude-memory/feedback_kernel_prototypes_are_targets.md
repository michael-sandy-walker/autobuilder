---
name: feedback-kernel-prototypes-are-targets
description: 2026-12-06 the user: unused kernel prototype types (events, contracts) are migration targets for T4-M work; keep them, move live behaviour onto them, delete the superseded legacy path instead.
metadata:
  type: feedback
---

On 2026-12-06 I deleted 27 kernel prototype types that nothing referenced (commit 87a95182: events like GoalCancelled and PolicyRegistered, ContractRevision, ContractType, GoalLifecycle, ArtifactStore). The user questioned it (relayed by Codex, then confirmed to me: "Yes, I did want the prototypes kept as targets for later work"). Codex restored them in 0e3a8d2f and mapped each to its owning T4-M ticket in docs/refactoring-plan.md.

**Why:** the kernel prototypes are the target design; "unused" means "not migrated yet", not "dead". The per-slice removal rule applies to the legacy side.

**How to apply:** in T4-M work, never delete a kernel prototype type because nothing references it. When two contracts overlap, move live callers onto the prototype and remove the legacy one (as Codex did: callers moved onto ArtifactStore, ContentStore removed, e91544ef). An audit of unreachable kernel types is documentation for the cutover map, not a deletion list. See [[project-codex-coordination]], [[feedback-readable-code-over-machinery]].
