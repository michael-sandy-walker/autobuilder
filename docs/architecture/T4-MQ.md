# T4-MQ design: the specification as a second artifact type

Written 2026-12-15 at `8e39fd16` under M-J. Requirements R5, R6 of [the reconciliation](../architecture-reconciliation.md).
Review sections 2.D, 3.D, priority 5; proposal section 4.

## What is there now

The kernel carries one artifact type, `autobuilder/project-file/1` (`CandidateManifestCapture.FILE_TYPE`);
`KernelEventReducer.importLegacyState` hard-codes it. Source, tests, build files and derived tests all publish as
that type through `publishMerge` / `publishRepair` / `publishImport` / `publishRestore`; the publisher, verifier and
integrator are tree- and build-specific. The project's specification (the seed and what project inputs add,
`PurposeService`, `bootstrap/seed.txt`, `meta/` ledger files) is written by its services directly, outside the
journal.

## Target design

- **Second type: `autobuilder/specification/1`** (decision D1) -- the project's specification as one artifact,
  materially different from a project file: not built, not compiled, changed by the operator and by project inputs
  rather than by evolution, verified by reading (obligations parse, no contradiction left unresolved), and consumed
  by the planner rather than by a build.
- **Per-type handlers outside the kernel**, the only place type-specific code lives: capture (what the artifact's
  content is), verifier (`VerificationCapability` from T4-MG: build gates for project files, a specification check
  for the specification), integrator (merge synthesis for files; input reconciliation for the specification),
  materializer (the fenced tree writer for files; the specification file writer for the specification).
- **The kernel is unchanged in kind:** identity, version, revision, change set, integration, verification receipt,
  rollback. `importLegacyState` takes the type from its caller.
- **Rollback for every type:** publishing an earlier `ContentReference` of the artifact as a new revision through
  the same integration (generalizing what `publishRestore` does for the whole tree).

## Migration steps

1. `importLegacyState` takes types from the caller; a test imports two types.
2. Handler interface (capture, verify, integrate, materialize) with the project-file implementation extracted from
   `KernelArtifactPublisher` / `FencedTreePublisher`; no behaviour change.
3. Specification handler; `PurposeService` and the input path publish the specification through the kernel
   instead of writing files.
4. Artifact rollback command path for any type.
5. The planner reads the specification from the published artifact.

## Dependencies

- T4-MG (verifier contract) for step 2's verify part; T4-MK (the specification is also the top of the knowledge
  model's user-requirement kind).

## Acceptance tests

| Test | Proves | Fails today? |
|---|---|---|
| A specification is created, modified (a project input), verified, accepted, published, versioned and rolled back through the kernel; journal replay reproduces each revision | Whole lifecycle for the second type | Yes |
| No kernel class names either type (source check over `kernel/`) | No type-specific kernel logic | Yes (`importLegacyState`) |
| The change outside the kernel for the second type is its handler and verifier only (the diff of step 3 touches no kernel file) | Adapter, not kernel change | -- |
| Project-file publication behaves as before (T4-MA drivers, interrupted publication, a field run) | First type intact | -- |

## Decisions (open until 2026-12-15; each recommended option accepted by the user)

- **D1, the second type:** the specification (recommended: it exists in every project and has a real consumer, so
  the type is not built for a test) or a non-file artifact such as a knowledge graph export.

## Log

- 2026-12-15: written. Released from its 2026-12-08 deferral by the authoritative review.
- 2026-12-15: the user accepted every recommended option of this design's open decisions ("Yes", on the index's table).
