---
name: project-refactoring-before-north-star
description: "2026-12-09 the user: finish the T4-M refactoring completely before resuming north-star work (Autobuilder building Autobuilder)."
metadata:
  node_type: memory
  type: project
  originSessionId: 56c91403-e259-4a92-b517-ef2cba07406f
  modified: 2026-12-09T19:11:05.595Z
---

On 2026-12-09 the user said: "Continue with the T4-M tickets. It's important that the refactoring is fully done before continueing with the north star."

**Why:** the user wants the modular structure settled first, so that north-star work (Autobuilder building itself, [[project-introspection-as-north-star]]) builds on the finished layout rather than on code still being moved.

**How to apply:** when picking work, the open T4-M tickets (T4-MF .. T4-MP, ending in T4-MN's release gate) come before north-star tickets (T4-DS, T4-EU, T4-EY, T4-FA, the T3 pipeline tickets). Run defects (T1) still get fixed when found, but do not displace T4-M as the session's main line unless the user says so. How each slice is written still follows [[feedback-readable-code-over-machinery]] and [[feedback-kernel-prototypes-are-targets]]; stays on branch `kernel-model` ([[project-kernel-model-branch]]).
