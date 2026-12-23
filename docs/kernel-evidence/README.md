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

## T4-MN end-to-end checks, December 13, 2026

At `93bc07bb`, after the legacy paths were retired, the three drivers ran against the packaged app with
disposable Neo4j instances and `qwen3.8` for auxiliary calls.

- [Cycle rerun](2026-12-13/fenced-cycle-rerun.json): the same candidate digests, verdicts (Entry accepted,
  Ledger rejected), published inputs, readback digest and role order as the T4-MA rerun. The journal holds 53
  events through the second cycle against 29 then; the difference is what later tickets journal (goal definitions,
  execution attempts, the provider path), with one publication, one fulfilment and one subsumption.
- [Project switch](2026-12-13/project-switch.json): A -> B -> A keeps A's identity, lineage and publication (two
  regrounding events per Continue, revisions 53, 55, 57), B starts at revision 2 with its own lineage, and the
  pre-journal Continue of B imports its file.
- [Interrupted publication](2026-12-13/publication-recovery.json), new driver
  [`kernel_publication_recovery.py`](../../scripts/kernel_publication_recovery.py): the Cashbook journal cut back to
  just after its publication started, with the created file written; Continue in the packaged app appends
  `IntegrationFailed` and `IntegrationRecovered`, removes the created file and records nothing completed or
  verified; the other inputs keep their recorded digests. The driver cuts the stored bytes (re-serialising rounds the
  stored decimals) and compares events after sorting the sets the journal re-serialises in per-JVM order (T5-CB).

| Timing | T4-MA (`9c5d6182`) | T4-MN (`93bc07bb`) |
|---|---:|---:|
| Accepted cycle, start to end (rerun; includes model calls) | 65.535 s | 61.182 s |
| Rejected cycle, start to end (rerun; includes model calls) | 46.846 s | 31.289 s |
| Builds in the accepted cycle | 5.779 s | 4.828 s |
| Builds in the rejected cycle | 2.606 s | 2.257 s |
| Journal replay from revision zero, first load | 392.374 ms (42 events) | 362.424 ms (53 events) |
| Same replay, median of 20 later loads | 7.138 ms | 5.831 ms |

```bash
mvn -o -DskipTests package
python3 scripts/kernel_cycle_baseline.py target/autobuilder-1.0.1-SNAPSHOT.jar
python3 scripts/kernel_project_switch.py target/autobuilder-1.0.1-SNAPSHOT.jar <cycle scratch path>
(cd scripts && python3 kernel_publication_recovery.py ../target/autobuilder-1.0.1-SNAPSHOT.jar <cycle scratch path>)
```

## T4-KO checkpoint restore through the journal, December 14, 2026

- Field run `2026-12-14_11-08-13` (firestarter v3, new project, build `49746948`): an operator rewind asked for
  mid-cycle at 11:11:30 was queued and performed at the next cycle boundary (11:12:11) back to the point at journal
  revision 60: one `checkpoint-restore` publication, two goals reopened, one retired as rewound out. The run went
  on to GOAL_FULFILLED at 11:37:59, SMOKE 23/23, preserved 23/23, 16 merges.
- [Restore driver](2026-12-14/checkpoint-restore.json), new
  [`kernel_checkpoint_restore.py`](../../scripts/kernel_checkpoint_restore.py), on a copy of that project (live
  revision 458) and a point of another lineage: (1) an operator rewind to the merged point at revision 194 puts
  back the 17 files that differed as one verified publication, leaves every earlier journal event unchanged, brings
  each goal to the status the rule gives (13 created since retired as rewound out, none closed again), the planner's
  GoalStack agrees, the rewind reports clean, no mark is left; (2) the other lineage's point is not listed and is
  refused ("belongs to another project"), the journal unchanged; (3) with the journal cut right after the restore's
  `IntegrationStarted` and the mark left behind, startup rolls the publication back (`IntegrationFailed`,
  `IntegrationRecovered`) and the first tick finishes the restore, the same files and goals as (1).

```bash
mvn -o -DskipTests package
python3 scripts/kernel_checkpoint_restore.py target/autobuilder-1.0.1-SNAPSHOT.jar data/firestarter data/firestarter-3
```

Closing checks, the same day:

- Neo4j: after the field run's operator rewind, all 20 of the run's goals in the persistent graph carry the planner's
  final status, and the rewound-out goal carries its tombstone (`rewoundOutInCycle`); it was reopened at 11:13:18 by
  the coverage review (the restored tree no longer built a runnable jar) and completed at 11:26. The driver now
  compares the disposable graph with the planner after its rewind (20 of 20 held, none differing; its empty graph
  holds no node to tombstone before the restore, so tombstones are read from the field run).
- Automatic rewind: two probe runs with a two- and a five-cycle grind window (`2026-12-14_11-59-08`,
  `2026-12-14_12-14-23`, both GOAL_FULFILLED 23/23) never went more than two cycles without a merge, so the loop
  never reached its rewind. `JournaledAutomaticRewindTest` makes the case happen with real parts -- the rewind
  policy at the halt edge over a real project journal, publisher, checkpoints and journal-backed planner: the loop
  goes back to its last merged point, the journal's published files are the point's, the given-up subgoal is open,
  the later one retired as rewound out, the restore clean.

## T4-MO slice 1: proposing a provider jar, December 14, 2026

[Proposal driver](2026-12-14/capability-proposal.json), new
[`kernel_capability_proposal.py`](../../scripts/kernel_capability_proposal.py): a provider compiled against the
packaged jar's own classes, put in a scratch home's capabilities folder beside one in the host's namespace; the
packaged app on a copy of the firestarter project and a disposable Neo4j lists both jars, registers the proposed
provider as the operator's candidate (pinned to the jar's digest, provenance with source revision `abc1234`,
status REGISTERED, not certified), refuses proposing it again and refuses the host-namespace jar, and after a
restart loads the jar again and still matches its registration.

```bash
mvn -o -DskipTests package
(cd scripts && python3 kernel_capability_proposal.py ../target/autobuilder-1.0.1-SNAPSHOT.jar ../data/firestarter)
```

## T4-MO slice 2: the certifier, December 14, 2026

Field run `2026-12-14_14-45-46` (firestarter v3, GOAL_FULFILLED, SMOKE 23/23) recorded 20 tasks under
`meta/capability-tasks/`. On a copy of that project in the packaged app, the
[same driver](2026-12-14/capability-certification.json), extended, has the certifier replay the 5 newest tasks with
the configured Maven compile in scratch copies: a provider answering "unusable" is refused (0 of 5 against the
built-in's 5 of 5); a provider writing `pom.xml` back unchanged is refused (no change counts as nothing -- before
that rule it was certified 5 of 5); a provider appending a comment to `pom.xml` is certified, 5 of 5, and stays
unpromoted. The last case is the limit of a compile-only bar: it asks that an answer change something and compile,
not that it does the task.

The bar, changed the same day at the user's word: a replayed answer counts when the loop's own evaluator accepts it,
against the evaluator's recorded verdicts on the built-in's answers. [Rerun](2026-12-14/capability-certification.json)
on the same copy with the local evaluator model: all three providers are refused -- the comment provider compiles on
5 of 5 tasks and is accepted on 0 of 5 (the built-in's answers on 5 of 5); the evaluator's reasons name what is
missing ("only modifies pom.xml (adding a comment) and does not implement any of the required POST /members endpoint
logic"). The compile-only run above is superseded.

## T4-MO slice 3: the operator's decisions, December 14, 2026

[Governance run](2026-12-14/capability-governance.json), the same driver extended: in the packaged app, promoting
the registered but uncertified ledger provider is refused ("this version has no certificate"), withdrawing it is
refused ("not possible while the version is REGISTERED"), revoking it is done, and a rollback to it is then refused
("not possible while the version is REVOKED"). The certification results of slice 2 repeat. The full path -- a
certified version promoted, superseded by a later one, rolled back -- is covered by
`JournalCandidateCapabilitiesTest.approvalsDoNotCarryAcrossVersionsAndARollbackBringsTheEarlierOneBack` and
`CapabilityLifecycleCommandsTest`; in the packaged app it waits for a provider the evaluator accepts (slice 4).

## The drivers after T4-MC, December 23, 2026

All four drivers pass on one build, the first time since December 15 (T6-Z, T4-MC). The scripted cycle's second goal is
raised as "Make the project build without changing a protected file" since T1-IE (2026-12-17), so the proxy, which
looked for the packaging wording, let the local model answer both of its prompts, and that candidate was rightly
accepted. The proxy now recognizes any build-fix goal. [Cycle baseline](2026-12-23/fenced-cycle-baseline.json): one
acceptance published, one scripted rejection held.
[Interrupted publication](2026-12-23/publication-recovery.json): rolled back through Continue. The project switch
(A -> B -> A) and the checkpoint restore through the journal pass as well.
