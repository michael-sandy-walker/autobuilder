# T4-MP design: governed changes to the architecture contracts

Written 2026-12-15 at `8e39fd16` under M-J. Requirement R12 of [the reconciliation](../architecture-reconciliation.md).
Review section 8 ("what T4-MP should really achieve"); proposal sections 8 (level 3), 11 phase 08. Starts after T4-MS.

## Target design

**What is governed:** the architecture contracts -- capability contract versions (`ContractReference`), kernel
policies and their parameters (e.g. T4-MG's acceptance policy), invariants, module boundaries (T4-MN's module
graph and bytecode rules), the capability descriptor schema. The kernel already has prototypes with no caller: the
domain types `kernel/domain/contract/ContractType` and `ContractRevision`, and the policy lifecycle events
`PolicyRegistered`, `PolicyActivated`, `PolicyDeactivated`, `PolicyRevoked` (`refactoring-plan.md`, remaining kernel
cutovers).

**The lifecycle, as kernel-recorded states of an `ArchitectureChange`:**

1. *Observed* -- a limitation, dependency problem or capability gap, with its evidence (from the stuck layer, the
   run records, the architecture suite).
2. *Proposed* -- the change to the architecture model: affected modules, contracts, responsibilities.
3. *Analysed* -- impact: capabilities, dependencies, invariants, compatibility, migration; a compatibility verdict
   (compatible / incompatible-with-migration / incompatible).
4. *Implemented* -- through ordinary governed capabilities, on a branch of the project (Autobuilder's own repository
   for self-changes).
5. *Verified* -- independently: the architecture suite (T4-MS), the regression suite, replay of supported older
   projects, the operational scenarios.
6. *Certified* -- against its declared acceptance criteria by an actor other than the proposer.
7. *Promoted* -- by the designated promoter under the governance rules; recorded with the contract revision it
   introduces.
8. *Evaluated after promotion* -- observed behaviour; operator review; rollback to the known working contract
   revision restores it.

**What it can never change:** the governance contracts themselves (the lifecycle, the independence rules between
proposer, certifier and promoter, the gate's own criteria) are outside what an `ArchitectureChange` may touch; the
kernel refuses such a proposal. Changing them is an operator act outside the loop.

## Migration steps

1. `ArchitectureChange` commands and events in the kernel (reusing the contract types and the policy lifecycle events).
2. Contract revisions: every capability contract and kernel policy carries a revision in the journal; consumers
   name the revision they were built against.
3. Compatibility checks: contract tests per revision; replay of supported older projects.
4. The lifecycle path end to end with a compatible change and an incompatible one (the original DoD).
5. Rollback to a known working contract revision.
6. The refusal of governance-contract changes.

## Dependencies

- **T4-MS** (blocking): Milestone A.
- **T4-MO** (blocking): the promoter actor and in-loop promotion.
- T4-MG D1 (policy parameters in the journal) makes the acceptance policy the first governed contract.

## Acceptance tests

| Test | Proves |
|---|---|
| A compatible contract change passes all eight states; supported older projects replay after promotion | The lifecycle works (original DoD) |
| An incompatible change without a migration is refused at analysis | Compatibility is checked (original DoD) |
| Rollback restores the previous contract revision and the system runs on it | Recovery (original DoD) |
| A proposal touching the governance contracts is refused by the kernel | It cannot redefine the rules of its own acceptance |
| A proposal produced by the loop itself passes the lifecycle with no operator step except the after-the-fact review | Level 3 in the loop |

## Decisions (open until 2026-12-15; each recommended option accepted by the user)

- **D1:** whether promotion of an architecture change is ever in the loop (as T4-MO does for providers) or always the
  operator's. Recommended: the operator's at first -- level 3 changes what governs everything else; revisit after
  the first changes are reviewed.

## Log

- 2026-12-15: written.
- 2026-12-15: the user accepted every recommended option of this design's open decisions ("Yes", on the index's table).
