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
