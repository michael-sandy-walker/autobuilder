# Kernel shadow evidence

These are three selected decisions from the December 3, 2026 T4-KF runs. Each directory preserves the original coverage row, evaluation, comparison, candidate manifests, shadow journal and referenced source blobs. The blob filenames are their SHA-256 digests.

| Sample | How it was exercised | Result |
|---|---|---|
| [Repaired CLI](2026-12-03/repaired-cli/) | The local model proposed a CLI parser. The first compile failed for a missing POM and the injector added one. | Legacy and kernel accepted the repaired candidate. The original and repaired manifests are linked. |
| [Rejected Entry](2026-12-03/rejected-entry/) | Cashbook compiled the model's Entry proposal in isolation, then received a scripted evaluator rejection. | Both paths rejected it, and its source was absent from the published tree when checked. |
| [Packaging override](2026-12-03/packaging-override/) | Cashbook received a scripted rejection for a Ledger fix. Its originating packaging gate ran Maven against the staged files, with suite-progress acceptance disabled. | Both paths accepted. The published file matched the stored blob and the published project passed all ten specification tests. |

From the repository root, report a sample with `python3 scripts/kernel_shadow_report.py docs/kernel-evidence/2026-12-03/<sample>`. Each sample contains one matched decision under the policy in effect at the time. The current policy requires additional acceptance evidence after a clean packaging pass. The shadow regression replays the archived packaging override and verifies that the package pass alone now yields a rejection.

The [December 4 Cashbook rerun](2026-12-04/package-evidence-required/) records the current rule. The Ledger candidate passed the real package gate, and a scripted model rejection held on both the legacy and kernel paths. The live tree was checked before stopping, and the proposed Ledger file was absent. The full run report records one acceptance and one rejection, both matched.

## T4-KI runs, December 4, 2026

These are three scripted Cashbook runs with `stage-merges`, `project-journal-enabled`, `shadow-enabled` and `require-merge-verdicts` on, so merge candidates came only from the project journal. Each directory keeps the project journal (`project-events.json`) and, under `content/`, the source of each file an accepted mutation changes, named by SHA-256. A `LegacyMergePublished` event's candidate digest is the content of the live file after the run.

| Sample | How it was exercised | Result |
|---|---|---|
| [Journal-selected merges](2026-12-04/journal-selected-merges/) | Two subgoals: create Entry, then add `Entry.memoLength()`. Both were accepted. | Acceptances at revisions 7 and 11, each published at 8 and 12. The second modifies the revision the first published. |
| [Test-gate acceptance](2026-12-04/test-gate-acceptance/) | The run copy dropped the `gate: tests` obligations. A Ledger summing absolute amounts was accepted and merged, then the test gate blocked closure. The correct Ledger got a scripted evaluator rejection. | The test gate on the staged candidate ran 10 tests with 0 failing and was the only accepting evidence: model REJECTED, no suite delta. The journal accepted, and the merge published it. The decision's shadow records are included for `kernel_shadow_report.py`. |
| [Restart with a carried candidate](2026-12-04/restart-carried-candidate/) | The first JVM was killed with SIGKILL as soon as the journal held Entry's acceptance (`journal-at-stop.json`). A second JVM continued the lineage and rejected every new evaluation. | The second JVM's first merge published the mutation accepted before the stop, in a later cycle than the one that proposed it. |

See T4-KI in the roadmap for the scenario details.

## T4-KJ fenced publication, December 4, 2026

[Cashbook run at `b00e814a`](2026-12-04/fenced-publication/) used only
`autobuilder.kernel.fenced-publication-enabled=true`. The scripted goals first
created `Entry.java` and then added `memoLength()` to it. Each candidate passed
a staged Maven compile in its own cycle. The second edit used the first
publication as its base.

| Edit | Accepted | Reserved | Published | Verified |
|---|---:|---:|---:|---:|
| Create `Entry.java` | 7 | 13 | 14 | 16 |
| Add `memoLength()` | 19 | 21 | 22 | 24 |

The archive keeps both changed sources, the staged build records, the executor
receipts, and the independent live readbacks. All eight content digests match
their filenames. The verifier's readback matches the full staged input manifest
in both cycles. The final live source matched the last recorded digest.

## T4-MA scripted cycle, December 6, 2026

[The baseline observation](2026-12-06/fenced-cycle-baseline.json) covers the first two completed cycles of the packaged app at `9c5d6182`. It used a disposable Cashbook project, local Neo4j, the branch's default fenced publication, shadow comparison and isolated probes. The local model handled auxiliary requests, while a proxy scripted the two candidate sources and evaluation verdicts. Candidate hashes, selected role order and cycle outcomes come from the captured observations and trace. The accepted publication's independent readback matched the non-generated published inputs after the rejected cycle. Journal counts are scoped through that cycle. The test app was stopped after checking both results.

The [cycle driver](../../scripts/kernel_cycle_baseline.py) uses the archived
candidate sources and sends auxiliary requests to a local OpenAI-compatible
model endpoint. The tested scenario uses `qwen3.8`. Override the model or the
endpoint with `--model` or `--upstream`. Run with Java 21, Maven dependencies for
the Cashbook build and Docker available.

The proxy recognizes the scripted prompts by text fragments. If a change
rewords a prompt, check the proxy match when investigating a verdict or digest
mismatch. The auxiliary model calls contribute to the elapsed cycle times.

```bash
mvn -o -DskipTests package
python3 scripts/kernel_cycle_baseline.py target/autobuilder-1.0.1-SNAPSHOT.jar
```

The cycle driver prints its scratch path and writes `cycle-baseline.json`
there. The [driver rerun](2026-12-06/fenced-cycle-rerun.json) reproduced
both verdicts, the candidate digests and the published input digests. Use
the scratch project as input to the
[project-switch driver](../../scripts/kernel_project_switch.py). It copies
the input and creates a fresh project B in a separate scratch directory. Give
it a disposable published project, such as the Cashbook baseline.

```bash
python3 scripts/kernel_project_switch.py target/autobuilder-1.0.1-SNAPSHOT.jar /tmp/autobuilder-fenced-cycle-...
```

The [project-switch record](2026-12-06/project-switch-baseline.json) shows A
continuing with the same lineage and publication on both visits. B has its
own lineage and journal. Each Continue of A appended two goal-regrounding
events. Each visit stopped and returned to home before another context bound
the run port. The final B visit simulated a pre-journal layout and imported
its existing file and goals through the normal Continue path.

| Timing at `9c5d6182` | Measurement |
|---|---:|
| Accepted Cashbook cycle, cycle start to cycle end | 77.007 s |
| Rejected Cashbook cycle, cycle start to cycle end | 47.298 s |
| Staged compile for the accepted publication, post-merge probe | 1.961 s |
| Accepted merge staging to verification receipt | 2.013 s |
| Rejected candidate's staged package gate | 2.413 s |
| Replay from revision zero through revision 42, first load | 392.374 ms |
| Same replay, median of 20 subsequent loads in the same JVM | 7.138 ms |

Cycle and build times come from the behaviour trace and the staging and
verification timestamps. The replay timings measured
`new ReplayingStateRepository(KernelSnapshot.empty(), fileJournal, new KernelEventReducer()).load()`
with `System.nanoTime()` on the saved Cashbook journal using the packaged
classes and JDK 21. The first call includes class and codec initialization.
Use the replay and staged verification timings for comparisons that need to
exclude model response time.
