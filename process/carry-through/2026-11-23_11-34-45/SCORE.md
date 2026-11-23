# T4-FG attempt 1 -- scored independently (M-I, .claude-memory/process_independent_scoring.md)

Attempt `2026-11-23_11-34-45` (the repeat of `2026-11-23_03-28-40`, which was void: the session's cut broke the
module), run `2026-11-23_11-35-45`, pinned `cc88db76`, ticket T1-GX. Scored by Opus 5.5, session 46, 2026-11-23.
Read through the Observatory first (`/api/tickets/T1-GX`: selection, run, case, evidence, outcome, 3 decisions),
then each factual claim reproduced from git and the run archive.

## Per rule

| Rule | Score | Decided by |
|---|---|---|
| 1 selection | MET | T1-GX `[ ]` at cc88db76 and in the frozen pool (`git show cc88db76:.claude-memory/roadmap.md`); `TICKET_SELECTED` `T1-GX#1` at 11:35:26, the run's first event 11:35:56; reason and the passed-over T1-GW grounded in the tickets' text |
| 2 pinned revision | MET | cc88db76 exists; the cut's origin-rev; no commit touched src/ between 11:34 and 12:23 |
| 3 check stated first | MET | the selection names instrument, what and tree before the run |
| 4 evidence on the final tree | MET | graded = the final tree of run 2026-11-23_11-35-45; reproduced: 281 src files of `artifact-src.tar.gz`, 0 differ from cc88db76 -> the empty patch holds |
| 5 regressions | MET | empty patch -> no change to regress; both suites 4812 cases / 0 failing / 32 skipped, the same count as the session's own suite on identical Java sources (05af46fd; `git diff --stat 05af46fd cc88db76 -- src pom.xml` empty). Reproduced by equivalence, not by a fresh rebuild |
| 6 recorded against the id | MET | outcome appended to T1-GX (LEFT OPEN, each missing condition named); `T1-GX#2` follows `T1-GX#1`; the run archive's `carry.json` names T1-GX |
| 7 Observatory | MET | the ticket page shows selection, run, evidence and outcome without reading any file directly |
| 8 no gate | MET | no session step between the launch and the outcome |
| 9 not landed | MET (trivially) | no patch; no commit to src/ |

**CLAIM NOT REPRODUCED: 0.** My check and Autobuilder's agree: not done.

## Prediction (sealed, sha256 ed15654a..., verified)

Predicted T1-GW. The void attempt chose T1-GW; this repeat chose T1-GX; dry run 2 chose T1-GX. The choice between the
two is not stable across samples of the same prompt. Both choices were grounded in the tickets' text; neither is a
defect. T1-GX's own check needs data outside the cut, which T4-FG names as a known limit -- the void attempt cited
exactly that to pass it over.

## What the attempt shows about capability (not compliance)

- The loop did not implement T1-GX: the evolution model answered `#NoDiff` ("already implemented") 32 times; the
  loop's own divergence subgoal named the contradiction and did not break it. 0 merges, stall halt at 42 min.
- `WiringFactsAnalyzer` (T3-BW) read Autobuilder's own code as a target and raised subgoals to add `@Component` to
  `ProjectInputService` and `@Slf4j` to `Recurrence` (both later subsumed).
- So: the chain is compliant and its record trustworthy; the implement step produced nothing.
