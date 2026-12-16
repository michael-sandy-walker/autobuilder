# Architecture ticket designs

One design per implementation ticket opened or reopened from the [2026-12-15 review](../kernel-model-architecture-review-2026-12-15.md)
(process rule M-J, `.claude-memory/meta_process.md`). Each holds the target design, migration steps, dependencies,
acceptance tests and the user's open decisions. The [reconciliation](../architecture-reconciliation.md) (T4-MR) is the
map across them; status lives in the roadmap.

## Order

The review's priorities, with the build-enforcement step moved first so every later move is checked by the build:

| Step | Ticket | Design | Blocks |
|---|---|---|---|
| 1 | T4-MN, modules the build enforces | [T4-MN](T4-MN.md) | T4-MM (runner classpath) |
| 2 | T4-MD, goal planning proposes, kernel decides | [T4-MD](T4-MD.md) | -- |
| 2 | T4-MC, run, lifecycle, cycle, attempts | [T4-MC](T4-MC.md) | T4-MF step 2, T4-ME step 4 |
| 2 | T4-ML, service contracts, controllers | [T4-ML](T4-ML.md) | -- |
| 3 | T4-MG, acceptance rule as a kernel policy | [T4-MG](T4-MG.md) | T4-MQ step 2 |
| 3 | T4-ME, capability catalogue | [T4-ME](T4-ME.md) | -- |
| 3 | T4-MF, two strategies | [T4-MF](T4-MF.md) | -- |
| 4 | T4-MM, isolated providers | [T4-MM](T4-MM.md) | T4-FN, T4-MO step 6 |
| 5 | T4-MK, knowledge model (with T2-FU) | [T4-MK](T4-MK.md) | -- |
| 6 | T4-MQ, the specification as second artifact type | [T4-MQ](T4-MQ.md) | -- |
| 7 | T4-MO, complete self-development flow (with T3-CH, T4-FN) | [T4-MO](T4-MO.md) | T4-MP |
| any | T4-MT, compatibility register | [T4-MT](T4-MT.md) | -- |
| any | T4-MU, journal persistence | [T4-MU](T4-MU.md) | -- |
| 8 | T4-MS, Milestone A gate | [T4-MS](T4-MS.md) | T4-MP |
| 9 | T4-MP, governed architecture changes | [T4-MP](T4-MP.md) | -- |

## Decisions, all designs (2026-12-15: the user accepted every recommended option)

| Design | Decision | Decided (recommended, accepted) |
|---|---|---|
| T4-MN D1 | Bytecode boundary check: ArchUnit (one online build) or an in-house class-file check | ArchUnit |
| T4-MN D2 | `tools` in the application module or a separate non-shipped module | Separate if run outside the app |
| T4-MD D1 | Single writer before closure extraction | Yes, as written |
| T4-MD D2 | A subgoal's failure blocks the root by its criteria's tie to the specification (or as a build/gate work item), not by creation position; priority apart; after step 3 | Yes (2026-12-16) |
| T4-MG D1 | Acceptance vote thresholds as journal policy parameters or code constants | Journal parameters |
| T4-ME D1 | Heuristics as evidence inside evaluation or each a capability | Evidence inside evaluation |
| T4-ME D2 | The capability inventory reviewed by the user before code | Yes |
| T4-MF D1 | Second strategy: deterministic workflow or exploratory | Deterministic workflow |
| T4-MM D1 | Sandbox: `bwrap` or Docker | `bwrap` |
| T4-MM D2 | `ReasoningEvolution` in-process or isolated | In-process |
| T4-MK D1 | Derived-knowledge store: project NDJSON projected to the graph, or the graph | Project NDJSON |
| T4-MQ D1 | Second artifact type: the specification, or a non-file artifact | The specification |
| T4-MO D1 | Promotions per project journal or global | Per project journal |
| T4-MO D2 | Withdrawal window: relative to the replaced version's record, or fixed | Relative |
| T4-MT D1 | Delete `RewindService.restoreTree` | Delete |
| T4-MU D1 | Proceed past the measurement if realistic journals are cheap | Proceed |
| T4-MP D1 | Promotion of architecture changes in the loop or the operator's | Operator's at first |
