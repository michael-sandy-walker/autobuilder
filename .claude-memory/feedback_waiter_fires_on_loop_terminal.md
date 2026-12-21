---
name: feedback-waiter-fires-on-loop-terminal
description: a run waiter must fire when the LOOP ends (terminal cycle result in the app log), not only on preflight's final PREFLIGHT line minutes later
metadata:
  type: feedback
---
Arm run waiters on the loop's own terminal line (`Result: GOAL_FULFILLED|GOAL_EXHAUSTED` in `data/<target>/logs/autobuilder.log`, or the app process exiting) AND on preflight's final `PREFLIGHT:` line, reporting at the first.

**Why:** 2026-09-24 run 12: the loop ended 19:44:41, preflight's scoring and archiving printed `PREFLIGHT:` at 19:46:52; the user saw the finish in the interface and asked "Why don't you notice, that the run finished?" Twice the same day the user noticed a finished run before I did.

**How to apply:** e.g. `until grep -qE "Result: GOAL_(FULFILLED|EXHAUSTED)" $APPLOG || grep -q "PREFLIGHT:" $LAUNCHLOG; do sleep 15; done`, then report the loop's terminal at once and the score when preflight lands. Related: [[feedback-monitor-every-terminal]], [[project-run-lifecycle-runbook]].

**Again 2026-12-21 (T4-MC step 1 field runs):** I armed both waiters on `PREFLIGHT:` alone although this rule existed; the loop of `2026-12-21_12-02-38` ended 12:20:45, preflight was still drafting proposals at 12:23 when the user asked "Why didn't you notice that it had finished?" A halt ends on a pause (`system_paused`), not a `Result:` line, so the surest loop-end signal is the JVM leaving: `until ! kill -0 $(cat <run_dir>/jvm.pid) 2>/dev/null || grep -q "PREFLIGHT:" <launch log>; do sleep 15; done` -- report the terminal from the run dir at once, the ledger and archive when `PREFLIGHT:` lands. Arm it this way from the launch command on, not after.
