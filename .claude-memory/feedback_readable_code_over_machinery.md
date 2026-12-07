---
name: feedback-readable-code-over-machinery
description: 2026-12-02 the user parked the goal-kernel branch because "I can read the code of kernel-work even less now"; named pure decision functions are fine, a command/phase/effect state machine with no consumer is not.
metadata:
  type: feedback
---

On 2026-12-01 Codex (over the fakechat channel) built a goal kernel with Claude reviewing: first pure policy functions (readable), then a step/effect protocol (`GoalLifecycleKernel.step`, retirement and exhaustion flows: command -> phase -> observation -> ordered effects -> a runner switch). It passed every check (suite, 1,586 checkpoint rewinds identical, two live runs 23/23) and still grew the main code by about 1,270 lines while `GoalPlannerService` shrank by only 189. The user: "The thing I'm getting nervous is: I can read the code of kernel-work even less now", then "let's forget kernel-work for now and continue with our north star: Letting autobuilder build autobuilder. With that Codex work only half documented, I guess, Autobuilder would get confused, too."

**Why:** the user must be able to read the code to steer it, and Autobuilder reads the same code and notes when it builds itself; indirection without a consumer costs both readers and buys nothing yet. Passing checks did not make it acceptable.

**How to apply:** measure readability as part of review, not only parity: net lines, files a reader must jump between to follow one path. Prefer straight-line code that calls small named decision functions; propose an effect/command protocol only when a concrete consumer (replay, separate execution) needs it now ([[feedback-when-a-guard-needs-a-guard-simplify]]). When another agent builds, say early if the shape is getting harder to read, before the slices pile up ([[feedback-flag-ceremony-cost-early]]).

The parked work: branch `kernel-work` (also `20261201-kernel-refactor`) at `ddbb85cf` on origin -- tickets T4-FN (closed there) and T4-FO, the "Architecture track" section, the direction note for the future-proof architecture proposal, and a gap-analysis page (https://claude.ai/artifact/EraTHvCa6myDNpuFqRNiBR). None of it is on `main`.

**2026-12-07, T4-MD item 6:** the user asked why the journal read-back needed a class of its own "instead of just using the goal classes". It did not: nearly every line was `planner.` state and it forced four planner members open -- planner code in another file. Check before extracting: does the new class hold state or I/O of its own and its own rules, or does it only reach into the owner? Pure mappings go beside their kind (`GoalEntityMapping`), lookups onto the class that produces the records.
