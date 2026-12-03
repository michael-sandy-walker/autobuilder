# Kernel-model branch: review and open work

Reviewed 2026-12-03 by Claude (Opus 5.5) at `ac60d795`, against `main` at `2c1ee13a`. This is a reading of
the code, the commits and the roadmap. The suite and the field runs were not repeated; test counts and run
results below are the ones the roadmap records.

The design the branch follows is copied in [kernel-gap-analysis.md](kernel-gap-analysis.md).

## What is on the branch

26 commits; about 7,000 added lines of main code and 1,500 of tests, 137 lines deleted.

| Part | Size | Where it came from |
|---|---|---|
| Kernel prototype (`kernel/`) | about 3,400 lines in one commit, `7d611555`, plus its docs, `b3dc2512` | The user's ChatGPT design conversation, before ChatGPT reviewed the branch |
| Kernel made executable, then extended | about 1,600 further lines in `kernel/` | Codex, `91229127` onwards |
| Shadow layer (`capability/adapter/`) | about 1,350 lines | Codex |
| Changes to code the loop runs today | `EvaluationAgent` +178/-30; `CompileProbeService`, `PackageGate`, `BootGate`, `TestRunGate`, `DerivedTests`, `TestDependencyEnsurer`, two heuristics, `HeuristicNegotiator` | Codex |
| Roadmap section "Kernel migration", tickets `T4-KA` to `T4-KL` | | Codex |

How it fits together:

- **The kernel** takes every change to project state as a command. It checks who sent it and which rules
  apply, lets a handler accept or reject it, and writes the result to an event journal that can be replayed.
  Working today: goal creation; proposing and accepting a change; reserving files for a merge, publishing
  them and recovering after a failed write. About 38 event types have no code that creates them. Most came
  with the prototype and describe flows the plan leaves for later.
- **The shadow layer** runs only with `autobuilder.kernel.shadow-enabled=true`. It records each candidate's
  exact bytes, build results, the model's verdict, every heuristic's vote and the test-suite change, asks the
  kernel for its own verdict and writes both to `meta/kernel-shadow`. `scripts/kernel_shadow_report.py`
  counts agreements and disagreements. The kernel decides nothing in a run. `FencedTreePublisher`, the
  reserved-file writer, is used only by tests; the existing merge still does every live write.
- **Checks in a disposable copy.** With `autobuilder.build.isolate-evaluation-probes` and
  `autobuilder.build.isolate-deferred-probes` (both off by default), compile, package, boot and test checks
  run in a throwaway copy of the project, and an accepted change with its injector repairs is staged for the
  same-cycle merge. A rejected candidate never touches `output/`.
- **`HeuristicNegotiator`** was split into small static functions so the shadow layer can replay a vote. As
  far as the reading goes its decisions are unchanged.

## How closely it follows the design

Codex numbered its tickets after the design's phases and kept its order.

| Design phase | What the branch did |
|---|---|
| K0 fix the prototype | Done as the design's first ticket specified (`T4-KA`, `91229127`) |
| K1 commands run and replay | Done (`T4-KA`, `37d4ae80`) |
| K2 to K3 exact candidates and their evidence | Done (`T4-KB`) |
| K4 compare decisions in shadow mode | Built (`T4-KB`); the parity ticket `T4-KF` is marked done, see below |
| 4.3 "isolated working trees ... publication only after the required checks" | Built as `T4-KC` |
| K5 merges, receipts, recovery | Observing legacy merges (`T4-KD`) and the reserved-file writer with recovery (`T4-KE`) built; staging the whole merge first (`T4-KG`) open |
| 4.2 acceptance must stay visible in the same cycle | Carried into `T4-KI` |
| 4.1 / 5.2 remembered criteria, graduation, superseded assessments | Deferred to `T4-KK`, as the design advises |
| K6 to K9 | Open (`T4-KH` to `T4-KL`) |

## Where it departs from the design

1. **The K4 exit criterion is not met.** The design's test for K4 is "Discrepancies understood and
   regression-tested." `T4-KF` is marked done on 8 matched decisions from two field runs and two scripted
   runs. The 55 disagreements in 466 decisions that Codex found in 51 archived projects are set aside as
   unreliable evidence (no byte-level record) and not explained; they were counted against an earlier, simpler
   comparison rule and have not been re-counted against the current one. The evidence behind the 8 sits in
   `/tmp/autobuilder-shadow-*` on the machine that ran them and will not survive it.
2. **The analysis the design asked for next was skipped.** Its section 10 says the next step is to trace "every
   filesystem write, acceptance-state update, rollback, persistence operation and downstream consumer": a map
   of who owns which write. No such map exists on the branch. It appears only as "Audit legacy writers" in the
   open `T4-KJ`, yet the reservation, publishing and recovery parts (`T4-KE`) were built without it.
3. **The kernel sits beside the existing code, not under it.** The design's goal is "refactoring it around the
   kernel rather than merely adding the kernel alongside it" without "two competing sources of truth". During
   shadow mode that is expected, but no ticket names which existing code is deleted at the switch-over; K6
   only says legacy metadata "becomes a projection".
4. **One policy was decided without review.** In shadow replay, a passing package check counts as acceptance
   evidence when the staged candidate is unchanged before and after the check, the command completed and the
   check applied no repair (recorded under `T4-KF`, "Policy"). The design does not cover this.
5. **5.2 is still open in code.** `GoalCompletionEvaluator` still lets any trusted negative assessment block a
   criterion, including one made on an older revision. The design calls this too restrictive; `T4-KK`'s DoD
   covers it.

## What the design does not weigh

Neither the ChatGPT conversation nor the tickets say anything about readability, size, or what the extra
layers cost the people and the loop that read this code. The user set the earlier `kernel-work` branch aside
on 2026-12-02 because the code had become harder to read. Here the kernel adds about 5,000 lines with one
real user (the shadow comparison), and the copy-based checks give `EvaluationAgent` and the build checks a
second path (copy or no copy) through rollback, the originating gate, test progress and staging. That cost
stays until the old path is deleted.

The design's own conclusion argues the same direction from the other side: "That is how we avoid designing an
elegant but less capable replacement." The existing code holds behaviour the kernel does not yet express, so
it stays until the kernel can do all of it.

## Smaller findings

- With `isolate-evaluation-probes` on, if the throwaway copy cannot be created, `EvaluationAgent.execute`
  logs a warning and returns the context unchanged: the cycle loses its evaluation with no signal or behaviour
  event.
- The commits carry the user's name and no mark that Codex wrote them.
- Correction to the first reading in chat: the en dashes and curly apostrophes the branch adds (roadmap, Javadoc)
  do not break a project rule. `scripts/charset_guard.py` is a blocklist and allows them outside Java code.

## Open work

Filed or updated in `.claude-memory/roadmap.md`, "Kernel migration":

- **`T4-KF` reopened** (in progress): explain the 55 archived disagreements against the current comparison
  rule, or show they no longer arise; keep the byte-linked examples somewhere that lasts (not `/tmp`); have the
  package-check policy reviewed.
- **`T4-KM` filed:** the write-ownership map the design asked for next. Every filesystem write,
  acceptance-state update, rollback, persistence operation and downstream reader, with its owner. Needed before
  `T4-KG` and `T4-KJ`. Map written 2026-12-03: [kernel-write-ownership.md](kernel-write-ownership.md).
- **`T4-KJ` note:** name the existing code that is deleted when publication moves to the kernel, and measure
  the line count and the number of paths through `EvaluationAgent` and `MergeAgent` before and after.

Not filed, worth deciding:

- Whether the copy-based checks (`bd7f64d2`, `ed4dfa22`, `a5d3f940`, `aa200842`, `af17b681`) should replace
  the in-place path instead of sitting beside it behind two flags. (2026-12-03, the user: work stays on
  `kernel-model`; nothing goes to `main` from this branch for now.)
- What `EvaluationAgent` should do when the copy cannot be created (fall back to the in-place path, or record
  the skipped evaluation).
