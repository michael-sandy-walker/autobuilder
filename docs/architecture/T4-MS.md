# T4-MS design: the Milestone A gate

Written 2026-12-15 at `8e39fd16` under M-J. Requirements R1-R14 of [the reconciliation](../architecture-reconciliation.md),
section 4 (negative tests). Review sections 4 ("the missing test category"), 8 (Milestone A), risk 5 (false
architectural completion).

## Target design

An `architecture` test suite (one package, run in the normal build) holding the review's eight architecture
acceptance tests, plus a gate procedure that closes Milestone A only when the suite passes *and* the review's eight
conditions are each shown by evidence that is independent of any single ticket's DoD.

| # | Architecture acceptance test (review section 4) | Built by |
|---|---|---|
| A1 | A capability is replaced without changing the execution engine | T4-ME |
| A2 | The planner is replaced without changing lifecycle rules | T4-MD |
| A3 | A different orchestration strategy uses the same capabilities | T4-MF |
| A4 | A second artifact type uses the same artifact lifecycle | T4-MQ |
| A5 | A provider attempting unauthorized filesystem access is stopped | T4-MM |
| A6 | A restart during every authoritative transition recovers to a consistent state | this ticket |
| A7 | A project runs without the original legacy persistence structures | this ticket, with T4-MT |
| A8 | A project runs using only the kernel and its declared ports, without Spring Boot | this ticket, with T4-MN |

A6, A7 and A8 have no other owner and are built here:

- **A6:** for each kernel command type that commits an authoritative transition (goal define/dispose/fulfil,
  mutation propose/accept, integration begin/verify/receipt/abort, capability register/certify/promote/suspend/
  revoke, attempt start/finish), a test kills the process (a child JVM, `destroyForcibly`) at each persistence step
  of that transition and reopens: the journal is at the previous or the new revision, never between, and every
  projection (planner tree, published tree, graph) matches the journal after recovery.
- **A7:** a project created fresh under the modular build, with no `GoalStack.json` history, no `mutations/*/meta.json`
  reader and no legacy observation events, runs a field cycle to publication; then the same with an archived
  project converted on open.
- **A8:** a plain Java program (no Spring on its classpath) opens a project journal through the kernel module and the
  persistence adapter, replays it, submits a goal definition and a scripted mutation through the ports, and reads
  the decisions back.

## Gate procedure (closes Milestone A)

1. The `architecture` suite passes in the full build.
2. For each of the review's eight Milestone A conditions, the evidence is named in this file: the test, the run
   stamp, or the reconciliation row reading "met" -- one line per condition, checked by someone other than the
   session that built the last ticket (a fresh session reads the evidence, M-I style).
3. One end-to-end development run through the new architecture on a versioned toy case, including a restart
   mid-run, recovery, and verified publication to `GOAL_FULFILLED`.
4. The kernel's JDK-only build still holds (T4-MN's kernel module).

## Migration steps

1. Create the `architecture` test package; move the existing architecture checks into it (`PublishedTreeWritersTest`,
   the kernel boundary checks, the layer checks or their T4-MN successors).
2. A6 harness (child-JVM kill at named persistence steps).
3. A7 and A8.
4. A1-A5 land with their owning tickets.
5. The gate procedure.

## Dependencies

- Every ticket named in the table; the gate is the last step of Milestone A and T4-MP's prerequisite.

## Acceptance tests

The table above is this ticket's acceptance test list; the gate procedure is its DoD.

## Open decisions for the user

- None.

## Log

- 2026-12-15: written.
