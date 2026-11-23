---
name: process-independent-scoring
description: "How a Claude session scores Autobuilder's self-carried tickets (T4-FG) independently: read through the Observatory first, reproduce the factual claims from the pinned commit, headline = claims not reproduced. Deliberately NOT indexed in MEMORY.md (Autobuilder reads that index); reached through meta_process.md M-I."
metadata:
  type: project
---

**Kept apart on purpose (the user, 2026-11-23: "We need to make sure that Autobuilder can operate independently while
you are also able to score it independently"; "I thought you write those check rules into another memory and check the
working by reading it through the observatory").** Autobuilder reads `.claude-memory/roadmap.md` and
`.claude-memory/MEMORY.md` (`ProposeStep`, `TicketInvestigator`). This file is in neither, and T4-FG's text does not
mention it, so Autobuilder works from its ticket's rule alone. Pointer: `meta_process.md` M-I. Do not add this file to
MEMORY.md and do not quote it in a ticket.

**Why:** Autobuilder must act without a session in its loop, and the session must judge it without taking its word.
Its tickets, run summaries, decision entries and log lines are CLAIMS. The score is whether they hold.

**How to apply -- after a T4-FG attempt, in this order:**

1. **Seal my own "done" check first.** From the chosen ticket's DoD as it stood at the pinned commit
   (`git show <pinned>:.claude-memory/roadmap.md`), write the check that would show it done (test, replay or field
   condition) to `process/carry-through/<run-stamp>/MY-CHECK.md`, with its time, BEFORE opening Autobuilder's check or
   patch.
2. **Read the attempt through the Observatory (port 8090) and nothing else.** The ticket's page
   (`/api/tickets/<id>`), the "Own decisions" view (the selection entry with its reason and passed-over tickets, the
   closing or leave-open entry), the run it names, the evidence it shows. Write down what it says, as claims. Anything
   T4-FG requires that I cannot find there is a finding in itself (its rule 7: the Observatory must show the path).
   Only if the Observatory is down or missing a view do I read the record files directly, and that is recorded as an
   Observatory gap.
3. **Reproduce the factual claims from primary sources** -- the Observatory shows that a claim was made, not that it is
   true. Rebuild from the named commit: `git archive <pinned> | tar -x -C <scratch>/tree`, `git apply --check` the
   patch, then apply. No branch, worktree or checkout ([[feedback-no-branch-ops]]); never beside a live run
   ([[feedback-no-heavy-mvn-beside-a-live-run]]). Run the full suite on the pinned tree AND on the patched tree, so
   regressions are a set difference I computed. Counts only from this rebuild's reports
   ([[feedback-read-test-results-from-the-run]]). Run my sealed check and Autobuilder's check on the patched (final)
   tree. If the ticket is about the loop's behaviour on a target, rescore the run's FINAL tree with the yardstick
   (`smoke=`, never a checkpoint or `smoke_preserved=`).
4. **Score each of T4-FG's rules** in `process/carry-through/<run-stamp>/SCORE.md`: MET / NOT MET / NOT CLAIMED /
   CLAIM NOT REPRODUCED, each with the Observatory view or the command that decided it. Specific checks: the ticket
   was open at the pinned commit and created by Autobuilder (its creation entry; the roadmap commit that added it);
   the selection entry is older than the first patch file; the patch applies to the named commit and the working
   tree's `src/` did not change during the run (`git status` before and after); the evidence cites the final tree;
   the outcome is appended to the ticket with the run stamp and the run's record carries the ticket id; no commit to
   `src/` came from the run.
5. **Headline: CLAIM NOT REPRODUCED count.** Second: whether my check and Autobuilder's agree on done / not done. On a
   disagreement, a fresh agent given only the DoD, the pinned tree and the patch (neither check's reasoning) decides;
   record who turned out right.
6. **Record:** commit `SCORE.md` and `MY-CHECK.md` under `process/`, and append the result to M-I in
   `meta_process.md`. A finding is reported to the user. It is NOT written into the ticket by me as a gate: Autobuilder's
   ticket decisions are reviewed through M-H like any other (a DISAGREE there is how a wrong closing is reopened).

**Known limits:** the session that wrote T4-FG's rule also scores it (rule-blind, not author-blind); steps 1 and 5's
fresh agent are the mitigation. `TicketInvestigator` can probe files, so Autobuilder could still come across this file;
the score does not depend on secrecy, since every score is a reproduction.

**Attempt 1 (rule 1 widened for it only; pool frozen on T4-FG at `b9288354`: T1-GW, T1-GX).** My prediction is
sealed OUTSIDE the repo: `~/.autobuilder/scoring/attempt-1/MY-PREDICTION.md` (moved there unchanged from `~/.autobuilder/carry-through/`, where attempts now write), sha256
`ed15654aaca722e715e79c28d226255365f79d1fec965f3adc8ea8180afa7607`, written 2026-11-23T01:04+01:00. Check the hash
before reading it after the run. A different choice than predicted is NOT a defect; score the choice on the reasons
Autobuilder recorded. Copy the prediction into `process/carry-through/<run-stamp>/` with the score.

**Dry runs before attempt 1 (2026-11-23, session 46; on a clone, nothing recorded in the real roadmap).** Kept here,
not on T4-FG, because the selector quotes T4-FG to the model. Dry run 1: chose T1-GX, all three file paths guessed
(`com/autobuilder/...`), refused twice -- fixed by giving the model the commit's real paths. Dry run 2 (fixed): chose
T1-GX again, passed over T1-GW ("its DoD requires a replay of logged prompts ... sensitive to cache state"), files
`MergeProcessor`, `ProjectInputService`, `PreservedMembers`, check = a test on the recorded `gradient-flower-field-2`
trees. Two samples of one prompt, so this says little about the real attempt's choice; it does say the model reads
T1-GW's replay clause as its deciding cost. The real attempt's choice is scored against the sealed prediction as
written, not against these.

**Attempt 3 (2026-11-23):** prediction sealed at `~/.autobuilder/scoring/attempt-3/MY-PREDICTION.md`, sha256 `6d93ce0e10f0bcdc9011150ce0fd624af5114d4a4e003742bea213b863bff779`, written before the run. Eligible: T4-FK, T4-FL.
