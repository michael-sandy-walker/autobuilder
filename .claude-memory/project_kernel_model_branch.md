---
name: project-kernel-model-branch
description: "2026-12-03 the user keeps kernel work on branch kernel-model, nothing goes to main from it for now; design copy and review live in docs/ there."
metadata:
  node_type: memory
  type: project
  originSessionId: 456d4630-36a4-4aa4-8ec8-563ba30abc98
  modified: 2026-12-03T13:27:05.396Z
---

Branch `kernel-model` (from `main` at `2c1ee13a`) holds the goal/mutation kernel: prototype from the user's own ChatGPT design conversation, then Codex's `T4-KA`..`T4-KL` tickets (shadow comparison, copy-based checks behind flags). On 2026-12-03 the user said: "Currently we're just working in kernel-model. Let's keep it that way."

**Why:** the user is developing the kernel direction on its own branch; it is separate from the parked `kernel-work` branch ([[feedback-readable-code-over-machinery]]).

**How to apply:** do not propose moving parts of it (e.g. the copy-based checks) to `main`. Before kernel work read `docs/kernel-gap-analysis.md` (the design, ChatGPT sections 4-10) and `docs/kernel-model-review.md` (review, open work: `T4-KF` reopened, `T4-KM` write-ownership map filed) on that branch.
