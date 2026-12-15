# T4-MN design: a modular monolith the build enforces

Written 2026-12-15 at `8e39fd16` under M-J. Requirements R9, R13 of [the reconciliation](../architecture-reconciliation.md).
Review section 3.A, priority 2.

## Target design

Five Maven modules under one parent POM, one Spring Boot deployment (the application module builds the jar). Each
module is a contiguous slice of today's layers (`LayerDependencyTest.LAYERS`), so no package moves upward:

| Module | Packages (today) | Depends on | Spring |
|---|---|---|---|
| `autobuilder-kernel` | `kernel` | JDK only | no |
| `autobuilder-contracts` | `util`, `event`, `model`, `capability` (the provider API), `run` (the shared run model) | kernel; Jackson annotations and databind | no |
| `autobuilder-infrastructure` | `settings`, `persistence`, `platform`, `port`, `client`, `investigate`, `graph`, `structure`, `build` | contracts, kernel | yes |
| `autobuilder-cognition` | `protocol`, `analysis`, `agent`, `goal` | infrastructure, contracts, kernel | yes |
| `autobuilder-application` | `adapter`, `core`, `roles`, `observability`, `config`, `controller`, `tools`, `home`, root | all | yes; builds the jar |

Measured at `8e39fd16` (references by name, as `LayerDependencyTest` counts them): `kernel`, `capability`, `run`,
`model`, `util`, `event`, `persistence` have no Spring import; `port` has one (`ModelPort` returns Spring's
`ResponseEntity`, about 75 call sites read it), so `port` goes to infrastructure, not contracts -- nothing in contracts
uses it. Two edges cross the proposed contracts/infrastructure line upward and are cut first: `run.goal.InputLedger.read(FileService)` and
`run.checkpoint.CheckpointRecord` -> `platform.StateBucket`.

Inside a module, the existing rules stay and become bytecode checks: the kernel's public contract versus its
internals (`KernelBoundaryTest`'s rule), and the layer order within infrastructure, cognition and application
(`LayerDependencyTest`'s rule restricted to each module). Bytecode sees fully qualified references, which closes
the bypass the review names.

The module layout is the review's illustration mapped onto real packages, not copied: "execution" and
"orchestration" are not modules of their own because today they live inside `core`; T4-MC splits `core`, and if
the split yields a cohesive runtime package set, a sixth module is added then (recorded in this file).

## Migration steps

1. Cut the two upward edges into `platform` from `run` (move `StateBucket` down or pass the bytes in; `InputLedger.read`
   takes a reader). `LayerDependencyTest` still passes; nothing else changes.
2. Parent POM with the five modules; move the source trees and their tests with `git mv` (one commit, no code edits).
   Tests move with the package they test; cross-module test fixtures (`testsupport`) go to a `test-jar` of the lowest
   module that needs them.
3. Wire the kernel module's isolated compile: `KernelIsolatedCompileTest` becomes redundant (the module has no
   dependencies) and is deleted in the same commit.
4. Bytecode boundary tests per module (decision D1) replacing `KernelBoundaryTest` and `LayerDependencyTest`;
   delete both in the same commit.
5. Packaging: the application module produces today's jar; preflight, `docker-compose`, the Observatory's launcher
   and `scripts/` that name `target/` paths are updated in the same commit.
6. Field run on the packaged jar and the T4-MA drivers.

## Dependencies

- None blocking. T4-MC, T4-MD and T4-ML will move code between packages; doing T4-MN first means their moves are
  checked by the build as they happen. T4-MM needs the contracts module as the classpath of an out-of-process
  provider.

## Acceptance tests

| Test | Proves | Fails today? |
|---|---|---|
| `mvn -pl autobuilder-kernel package` with an empty local classpath | The kernel builds with no dependency | Not expressible today (one module) |
| A reference from `autobuilder-contracts` to `org.springframework` or to any higher module does not compile | Contracts stay free of Spring and of the application | Not expressible today (one module) |
| Per-module bytecode test: no class outside `kernel` and the kernel adapters references a kernel internal package (handler, rules, persistence codecs), counting fully qualified uses | The kernel's public contract holds, no FQN bypass | Not checked today for FQNs |
| Per-module bytecode layer test | Layer order inside each module | -- |
| Full suite, packaged-jar field run to `GOAL_FULFILLED`, T4-MA drivers (Continue, A -> B -> A, interrupted publication) | The application runs through the modular build | -- |

## Decisions (open until 2026-12-15; each recommended option accepted by the user)

- **D1, the bytecode check:** ArchUnit (the proposal names it; not in the local Maven cache, so one online build is
  needed) or a small in-house check over class files with the JDK's `ClassFile` reader (no new dependency).
  Recommended: ArchUnit -- it is the standard tool, and the in-house reader would be code to maintain.
- **D2:** whether `tools` (developer tools such as `GENASummarizer`) belongs in the application module or in a
  separate, non-shipped module. Recommended: separate, if any of it is run outside the app; otherwise application.

## Log

- 2026-12-15: written. Overturns the 2026-12-10 decision "Maven modules: not adopted" (the user made the review authoritative).
- 2026-12-15: the user accepted every recommended option of this design's open decisions ("Yes", on the index's table).
- 2026-12-15: `port` placed in infrastructure, not contracts (it carries Spring's `ResponseEntity`; nothing in contracts uses it); contracts depends on Jackson. Step 1 done: `run` reaches only `kernel` and `model` (`InputLedger.parse(String)` replaces `read(FileService)`; `CheckpointRecord` no longer imports `platform.StateBucket`).
