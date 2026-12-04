# Kernel shadow evidence

These are three selected decisions from the December 3, 2026 T4-KF runs. Each directory preserves the original coverage row, evaluation, comparison, candidate manifests, shadow journal and referenced source blobs. The blob filenames are their SHA-256 digests.

| Sample | How it was exercised | Result |
|---|---|---|
| [Repaired CLI](2026-12-03/repaired-cli/) | The local model proposed a CLI parser. The first compile failed for a missing POM and the injector added one. | Legacy and kernel accepted the repaired candidate. The original and repaired manifests are linked. |
| [Rejected Entry](2026-12-03/rejected-entry/) | Cashbook compiled the model's Entry proposal in isolation, then received a scripted evaluator rejection. | Both paths rejected it, and its source was absent from the published tree when checked. |
| [Packaging override](2026-12-03/packaging-override/) | Cashbook received a scripted rejection for a Ledger fix. Its originating packaging gate ran Maven against the staged files, with suite-progress acceptance disabled. | Both paths accepted. The published file matched the stored blob and the published project passed all ten specification tests. |

From the repository root, report a sample with `python3 scripts/kernel_shadow_report.py docs/kernel-evidence/2026-12-03/<sample>`. Each sample contains one matched decision. See T4-KF in the roadmap for the complete run counts and the outstanding analysis of the archived disagreements.

## Journal-selected merges, December 4, 2026

[journal-selected-merges](2026-12-04/journal-selected-merges/) is one controlled Cashbook run (T4-KI, build `95cdff7e`) with `stage-merges`, `project-journal-enabled`, `shadow-enabled` and `require-merge-verdicts` on. Merge candidates came only from the project journal. A scripted model proxy (`scripted-model-proxy.py`, written by Codex) planned two subgoals, proposed `Entry.java` and then `Entry.memoLength()`, and accepted both. Other prompts went to the local model.

| What | Where |
|---|---|
| The journal: two acceptances (revisions 7 and 11), each followed by a `LegacyMergePublished` (8 and 12); the second modifies the revision the first published | `project-events.json` |
| The bytes each publication recorded, named by SHA-256 | `content/` |
| The live `Entry.java` after the run; its digest is the last publication's content digest | `Entry.java.published` |
| Legacy and kernel verdicts compared: 2 of 2 agree | `shadow-report.json` |
| The run as executed | `run.sh` |

`run.sh` and the proxy keep the paths they ran with: a scratch jar and a fixture under `/tmp`. The run did not include a restart, a carried proposal, a deferred or retired candidate, or a write outside the journal. Unit tests cover those paths.

## Test-gate acceptance, December 4, 2026

[test-gate-acceptance](2026-12-04/test-gate-acceptance/) is a controlled Cashbook run (T4-KI, build `95cdff7e`) with journal verdicts required. Its run copy drops the `gate: tests` obligations, so suite progress cannot accept anything. The scripted model accepted Entry with a Ledger whose `balance` sums absolute amounts. After the merge, the test gate blocked closure with 2 of 10 spec tests failing and created a test-gate subgoal. The model then proposed the correct Ledger, and the scripted evaluator rejected it. The originating test gate ran the suite on the staged candidate: 10 run, 0 failing, over the five recorded input files. The journal accepted the candidate on that measurement alone (`evaluation-repair.json`: model REJECTED, no suite delta, gate PASSED), and the merge published it (`Ledger.java.published` is the correct fixture).

## Restart with a carried candidate, December 4, 2026

[restart-carried-candidate](2026-12-04/restart-carried-candidate/) runs the same Cashbook setup in two JVMs. The first planned Entry, proposed it and accepted it. `run.sh` killed that JVM with SIGKILL as soon as `MutationAccepted` was in the journal. `journal-at-stop.json` ends there, and `Entry.java` was not yet live. The second JVM continued the lineage (`CONTINUE_LINEAGE`), and its scripted evaluator rejected everything, including its own new Entry proposal. Its first merge published the candidate accepted before the stop, in a later cycle than the one that proposed it. The `LegacyMergePublished` event names that mutation, and the live file's digest is the recorded content.
