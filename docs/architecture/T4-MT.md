# T4-MT design: a register of compatibility adapters, each with a way out

Written 2026-12-15 at `8e39fd16` under M-J. Requirement R11 of [the reconciliation](../architecture-reconciliation.md).
Review risk 2 (permanent legacy adapters).

## What is there now

T4-MN step 4 inventoried every `Legacy*` class and "legacy" path in `src/main` on 2026-12-13, removed those whose
stored data had migrated, and listed the kept ones with a reason. Found since: `MergeRollbackService.publishVerified`
has no caller; `RewindService.restoreTree` (the direct tree swap) runs only for a project without a journal, which
every opened project now has (`AutobuilderService.performStart` -> `KernelArtifactPublisher.initialize`). Classes
still named `Legacy*` include `LegacyMutationEvidence` (T4-MG removes it) and the kernel adapters' legacy
observation paths.

## Target design

- **`docs/architecture/compatibility-register.md`:** one row per adapter or compatibility path: what it is
  compatible with (a stored format and its versions, an old project layout, a not-yet-migrated caller), its input
  and output contract, its removal condition (a data migration done, a ticket's step), the test proving it cannot
  commit a decision except through the kernel, and the owning ticket.
- **Two kinds allowed, one not:** readers of old stored formats (allowed while such data exists), temporary migration
  wrappers with a named removal step in a T4-M ticket (allowed until that step), and permanent second execution
  paths (not allowed; removed).
- **A check keeps the register true:** a test lists `Legacy*` classes and classes carrying a `@Compatibility`
  annotation (with purpose and removal condition as attributes) and requires each in the register, and the reverse.

## Migration steps

1. Scan `src/main` (names, "legacy"/"compat" in identifiers and comments, the T4-MN step 4 list); write the register.
2. Delete what has no purpose: `MergeRollbackService.publishVerified`; `RewindService.restoreTree` if no supported
   stored state reaches it (decision D1).
3. `@Compatibility` annotation on every kept adapter; the register check.
4. A no-authority test per kept adapter (it can only submit through `KernelSubmissionService` or read).

## Dependencies

- None blocking. T4-ME and T4-MG add and remove rows as their wrappers come and go.

## Acceptance tests

| Test | Proves | Fails today? |
|---|---|---|
| The register check: every annotated or `Legacy*` class is in the register and every row's class exists | The register stays true | Yes (no register) |
| Each kept adapter's no-authority test | No competing authority | Yes (not written) |
| `MergeRollbackService.publishVerified` and other purposeless paths are gone (the scan finds none without a register row) | No permanent second paths | Yes |

## Decisions (open until 2026-12-15; each recommended option accepted by the user)

- **D1:** `RewindService.restoreTree` (direct swap without a journal): delete (recommended: every project gets a
  journal when it opens, so no supported state reaches it) or keep as a reader for projects rewound before opening.

## Log

- 2026-12-15: written.
- 2026-12-15: the user accepted every recommended option of this design's open decisions ("Yes", on the index's table).
