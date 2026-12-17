---
name: feedback-count-callers-before-recommending-a-cut
description: "Before recommending an order or a cut in a refactoring, map who calls what and count the callers; and give the true reason when a recommendation is withdrawn."
metadata:
  type: feedback
---

Before recommending the order of extraction steps, or how a value reaches its new owner (argument, field, own read), map the call graph between the parts and count the callers the choice touches. Recommend only after that.

**Why:** 2026-12-17 (T4-MD step 8), twice in one session. (1) The step-8 group order (closure first) was sized by sorting methods into the design's ownership table; the closure applied its verdicts through the planner's writes and the planner's promotion called the closure, so it could not go first -- I then re-planned to seven parts without saying why, and the user asked "You planned it otherwise. What happened? Did you lose some context?" (2) "Pass the specification as an argument" was recommended without counting: ~40 call sites in eight classes would have had to fetch it from the planner. When I withdrew it as "doesn't work", the user asked "Is it really that it doesn't work or that you see it as too much work to move?" -- it did work; it defeated the step's aim. The user then asked whether it could leave the planner altogether, which was the better answer (`PurposeService`).

**How to apply:** for a refactoring plan, run a call graph over the class first (a script over members and references takes minutes) and name which part depends on which before proposing an order. When a finding contradicts an agreed plan, say so plainly, name the smallest change to the plan, and ask -- do not hand over a new plan. When withdrawing a recommendation, state the real reason (cost, aim, risk), not "it doesn't work" unless it literally cannot be built. Related: [[feedback-options-before-building-and-stop-weak-batches]], [[feedback-a-question-is-not-a-work-order]].
