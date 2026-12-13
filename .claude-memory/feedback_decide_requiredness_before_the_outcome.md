---
name: feedback-decide-requiredness-before-the-outcome
description: Never make a closure rule pass by reclassifying work after it failed (required -> optional, open -> subsumed); requiredness is decided before the work, the journal's rule is the only authority on "done"
metadata:
  type: feedback
---

2026-12-13 (T4-MN step 6, reverted `6fd39823`): I recommended making the planner's closure rules
"agree" with the journal by marking a given-up subgoal optional at the moment it would block the
root, and subsuming a let-go item. The user asked: "Now an unfulfilled goal will get fulfilled?"
In effect yes -- the root closed over work that was not done. The user: "Ok, revert it".

**Why:** a rule that changes a subgoal's requiredness or outcome *because* it failed makes the
kernel's guarantee ("no fulfilled root over a failed required subgoal; no closure without a
confirming reading") only as strong as the planner's rule -- the shape of all four recorded false
completions ([[project-false-completion-unmasked]]). A false give-up is visible and reopenable; a
false completion looks like success.

**How to apply:** when a planner rule and the journal disagree on closure, the journal wins; do not
route around it. If a relaxation is wanted, it must be decided before the outcome (classify at
definition time, as extra origin is; do not submit planner-authored criteria as required), never
at the moment the failure would block. Say plainly what a change does to "done" before recommending
it -- I had called the journal right on the let-go and then routed around it anyway.
