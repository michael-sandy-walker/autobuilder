---
name: project-future-proof-architecture-direction
description: "2026-12-01 the user named an architecture proposal (capability-oriented, minimal kernel, governed self-development) as \"where we should currently head to\"; T4-FN's goal kernel is its first slice."
metadata:
  node_type: memory
  type: project
  originSessionId: 5754a550-c770-4fd6-a7e8-7c0168b5343e
  modified: 2026-12-01T21:44:54.150Z
---

On 2026-12-01 the user pointed at `~/Downloads/Autobuilder-Future-Proof-Architecture.pdf` ("Autobuilder: a future-proof modular architecture", 9 pages) and said: "This is where we should currently head to."

Its content, in short: a minimal technology-independent kernel (goals, proposals/mutations, evidence, state transitions, policies, provenance) below a cognition/strategy layer and above a capability registry, capabilities and technology adapters; agents become compositions of capabilities; artifacts generalised beyond source code; control plane separated from execution plane, the Observatory a client of the control plane; orchestration strategies interchangeable (AdaptiveExecutionEngine the first); knowledge/evidence first-class (facts vs hypotheses vs conclusions); self-development in three governed levels (artifact, capability, architecture), never changing acceptance criteria because they cannot be met; an 8-phase incremental migration (boundary discovery, stable contracts, capability registration, strategies, artifacts, control/execution split, capability self-development, governed architectural evolution); executable fitness functions (module dependency, contract, historical ticket replay, event replay, provider substitution, permission isolation). It says itself it was written without inspecting the current repository and asks for a gap analysis against the repo before any tickets.

**Why:** the user's stated direction for the architecture, after T4-FN (goal lifecycle kernel, commits 71f19578..ff796fdd) was built with Codex.

**How to apply:** treat T4-FN as phase 02 for goals only; mutations, evaluations and execution results are not yet kernel contracts, and `kernel/` still imports `goal.GoalStatus` and `goal.ClaimRefutation`. Recorded (the user, 2026-12-01: "It should be tracked inside the roadmap") as the section "Architecture track" in `roadmap.md`: phases mapped to tickets with ordinary tier ids, no bodies there, queue order unchanged ([[feedback-roadmap-is-the-queue]]). Gap analysis page: https://claude.ai/artifact/EraTHvCa6myDNpuFqRNiBR. Prior constraints that still bind: [[project-target-domain-plugin-design]] (T4-DD deferred by the user "until everything is stable"), [[project-local-first-constraint]], [[feedback-when-a-guard-needs-a-guard-simplify]]. The proposal's "historical ticket replay" is what carry-throughs and forward cases already do.
