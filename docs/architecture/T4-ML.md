# T4-ML design: application services with ownership contracts, controllers that only translate

Written 2026-12-15 at `8e39fd16` under M-J. Requirement R10 of [the reconciliation](../architecture-reconciliation.md),
section 3a (`AutobuilderController` map). Review sections 5 ("application services: weak"), priority 1.C, risk 1.

## What is there now

`AutobuilderController` (1,140 lines, 53 endpoints, 22 collaborators) serves nine unrelated endpoint groups and calls
services, the planner, the kernel and the behaviour history directly. The run's services are project-scoped (one
Spring context per project through `ProjectLauncher`), write commands share one lock and one refusal shape (the
closed T4-ML). No service has a written statement of what it owns.

## Target design

- **Ownership contract per application service**, in its class comment and in the reconciliation's section 3a:
  owns (state it alone writes), reads (state it only reads), commands (operations it may submit). No two services own
  the same state; a service whose contract is "calls X" is removed.
- **One controller per endpoint group**, each calling one application service and translating HTTP only:

| Controller | Service | Ticket that builds the service |
|---|---|---|
| `RunController` (start, goal, bootstrap, cycle, evolve, reset, pause, resume, signals, coverage review) | `RunCoordinator`, `ProjectLifecycle` | T4-MC |
| `StatusController` (status, live, live events, usage) | Read models | this ticket |
| `RecoveryController` (checkpoints, rewind) | `RecoveryCoordinator` | T4-MC |
| `InputController` (inputs, conflicts) | `InputService` (from `AutobuilderService`'s input methods, `ProjectInputService`, `StatedInputService`) | this ticket |
| `CapabilityImportController` | `CapabilityImportService` | -- (exists) |
| `IntegrationController` (merge sessions, match projects) | `MergeSessionService`, `ProjectMatchService` | -- (exist) |
| `UnderstandingController` (cold read, targets, reverse engineering) | an `UnderstandingService` over the cold-read and reverse-engineering classes | this ticket |
| `ProposalController` (propose, reviews) | `ProposeStep` (Q1: after-the-fact review stays) | -- |
| `ServicesController` | `ProjectServices` | -- |

- **Read models** answer status queries from committed state with the journal revision they reflect (the closed
  T4-ML's `journalRevision`), never from a live service's fields.

## Migration steps

1. Write the ownership contracts for the existing services (`ProjectInputService`, `MergeSessionService`, ...).
2. Split the controller group by group, each in its own commit, endpoint paths unchanged (the web UI and the
   Observatory keep working): understanding, integration, imports, proposals, services first (their services exist),
   then inputs (with `InputService`), status (read models), run and recovery (after T4-MC's owners exist).
3. Delete `AutobuilderController`.

## Dependencies

- T4-MC for the run and recovery groups. The other groups do not wait.

## Acceptance tests

| Test | Proves | Fails today? |
|---|---|---|
| Every endpoint path answers as before (a recorded request/response set over the 53 endpoints, replayed) | No workflow broken | -- |
| Each controller depends on exactly one application service plus HTTP types (bytecode) | Controllers translate only | Yes |
| No two services' contracts claim the same state (a check over the contracts' declared owned state) | No competing ownership | Yes (no contracts) |
| Status answers carry the journal revision and never read a service field directly (bytecode on the read models) | Projections report committed state | Partly |
| A -> B -> A through the project picker; Observatory `check_page.js` | Entry points and UI intact | -- |

## Open decisions for the user

- None.

## Log

- 2026-12-15: written.
- 2026-12-23: built, at the user's word before T4-MC step 6. Steps 1 to 3 in one piece: 17 services state what they
  own, read and command, in their class comments and in the reconciliation's section 3b (`OwnershipContractsTest`: no
  state owned twice, every service a controller uses has a contract); `AutobuilderController` is gone, nine controllers
  serve its 52 endpoints (the 53 above was a miscount) with the paths unchanged (`ControllerSurfaceTest`).
  - **Against the table above:** `/start-state` and `/targets` went to `StatusController`, since they only read.
    `/services` goes through `UnderstandingService`, because the answer starts a waiting reverse-engineering job.
    `RunController`, `RecoveryController`, `CapabilityImportController` and `IntegrationController` hold two services
    each. `InputService` brings chosen capabilities in: the import service cannot, evolution reads it, and the run
    needs evolution (the application did not start with it the other way round).
  - **Logic that left the controller:** the refusal of a goal while the project is being reverse-engineered
    (`RunCoordinator.setRootGoal`), the order of recording a services answer and restarting the job
    (`UnderstandingService`), the checkpoints' description (`RestorePoints`), the status and start readouts
    (`RunReadout`).
  - **Same answers:** 64 requests over 47 of the endpoints, asked of the old and the new packaged build on scratch
    copies, fresh and continuing a project (15 checkpoints, one real rewind): 64 of 64 equal both times. Not asked:
    `/reset`, `/propose`, `/propose/reviews`, `/coverage-review`, `/reverse-engineering/job` (POST) -- they start
    cycles, builds or model calls. A -> B -> A passes on the packaged jar.
  - **Open:** "status answers never read a service field": `RunReadout.status` still takes the cycle's name, score and
    verdict from the context `RunCoordinator` holds, because the journal does not record them; it names the journal
    revision beside them. `check_page.js` was not run (it needs the Observatory's server; its page and the answers it
    reads are unchanged). A field run on this build.
- 2026-12-23: field run `2026-12-23_01-48-46` (with T4-MC step 6): GOAL_FULFILLED, 23/23, the run started, watched and scored
  through the split controllers. The status's cycle fields stay the run's context (the user's "Yes, please", read as
  covering this too).
