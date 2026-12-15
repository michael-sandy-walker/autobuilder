# T4-MU design: an append-only journal whose costs do not grow with its length

Written 2026-12-15 at `8e39fd16` under M-J. Requirement R14 of [the reconciliation](../architecture-reconciliation.md).
Review section 4 (journal scalability). Takes in T5-CB (old events' bytes change on every append).

## What is there now

`persistence/FileEventJournal` keeps `meta/kernel/project-events.json` as one JSON array: each append reads and
parses every event, adds the new ones and atomically replaces the file (temp file, rename, directory sync), under a
cross-process file lock plus a JVM-wide `static WRITER_LOCK` shared by every journal instance. `ProjectKernel`
decides whether its replayed view is stale by reading the whole file and hashing it (SHA-256). The largest real
journal, `data/firestarter`, is 366,938 bytes today. T5-CB: sets serialize in the JVM's iteration order, so old
events' bytes change when the file is rewritten.

## Target design

- **Segments of line-delimited events:** `meta/kernel/journal/segment-<first revision>.ndjson`, one event envelope
  per line, canonical JSON (sorted keys and sets, which closes T5-CB), a new segment past a size bound. Appending
  writes only the new lines (`O_APPEND` + `fsync`), never rewriting old bytes.
- **Head record:** `meta/kernel/journal/head.json` (revision, last segment, its length and the running hash of the
  chain) replaced atomically after each append; an append is committed when the head names it. Lines past the head
  after a crash are truncated on open (crash recovery equals today's atomic-rename guarantee).
- **Command index:** command id -> revision kept beside the head (rebuilt from segments if missing), so duplicate
  detection does not scan.
- **Locking:** the cross-process file lock per journal stays; the JVM-wide static lock becomes per journal, so two
  projects' journals do not block each other.
- **Staleness check:** compare the head's revision and chain hash, not the file's bytes.
- **Migration:** on first open, an array journal is converted into a first segment; the replayed state's digest
  before and after must match or the conversion is refused and the array kept.

## Migration steps

1. Measure first: append, open and staleness-check time against journal length (synthetic journals to 10^5 events,
   and the real ones); recorded in this file. If the costs are flat enough at realistic lengths, the remaining steps
   are re-decided with the user (decision D1).
2. Canonical serialization (T5-CB) in the current format.
3. Segment writer and reader behind `EventJournal`; head and command index.
4. Per-journal lock; head-based staleness.
5. Conversion of existing journals; the array writer is deleted.

## Dependencies

- None. Independent of the other T4-M tickets; can run in parallel.

## Acceptance tests

| Test | Proves | Fails today? |
|---|---|---|
| Append and staleness-check time measured at 10^3, 10^4, 10^5 events stay within a constant factor | Costs do not grow with length | Yes (linear) |
| An append never changes the bytes of an earlier event (byte comparison before and after) | Append-only; T5-CB | Yes |
| Writers on two projects' journals in one JVM proceed concurrently (timing test with a held lock) | No JVM-wide lock | Yes |
| A crash simulated between line write and head update: on reopen the journal is at the previous revision, no partial event | Atomicity kept | -- |
| Every archived journal converts and replays to the same state digest | Migration is lossless | -- |
| `ProjectKernelTest`, `KernelSubmissionServiceTest`, T4-MA drivers | Behaviour preserved | -- |

## Decisions (open until 2026-12-15; each recommended option accepted by the user)

- **D1:** whether to proceed past step 1 if the measurement shows realistic journals (today's largest is ~0.37 MB)
  are cheap enough. Recommended: proceed anyway -- the review asks for a persistence design that does not degrade,
  and T5-CB needs the canonical form regardless.

## Log

- 2026-12-15: written.
- 2026-12-15: the user accepted every recommended option of this design's open decisions ("Yes", on the index's table).
