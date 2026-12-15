# T4-MO design: the complete self-development flow for capabilities

Written 2026-12-15 at `8e39fd16` under M-J. Requirement R12 of [the reconciliation](../architecture-reconciliation.md).
Review section 8 ("what T4-MO actually achieved"), priority 6, risk 7; proposal section 8 level 2. Covers T3-CH;
T4-FN is the input stage.

## What is there now

Built and closed 2026-12-14: jar and installed providers proposed (`/proposals`), certified automatically by
`CapabilityCertifier` against the built-in replayed on recorded tasks (`CandidateTasks`), promoted by the operator,
selected (one active version per capability id), suspended, resumed, withdrawn; the kernel enforces independence
(proposer, certifier and promoter differ). Missing: certification starts only when asked (T3-CH); promotion is
always the operator's, while the user decided on 2026-12-14 that for a provider the loop builds itself "the process
should be in the loop"; whether a promotion carries into a new run is undecided; the loop builds no provider (T4-FN).

## Target design

- **Certification on submission** (T3-CH): a proposal starts certification at once; the certified version reaches
  the operator as a decision in the Observatory (externally proposed) or the in-loop promoter (self-built).
- **In-loop promoter:** a kernel actor `autobuilder:promoter`, distinct from proposer and certifier, with authority to
  promote and withdraw only versions whose provenance says "built by this loop" (T4-FN's `Autobuilder-Source-Revision`).
  Its rule, recorded with each decision: promote a certified version when its certification beat the active one;
  withdraw it when post-promotion evaluation (below) falls behind the replaced version over a stated window. Operator
  promotion stays for externally proposed providers; the operator may revert any in-loop decision afterwards (M-H).
- **Post-promotion evaluation:** after promotion, each attempt's accepted/refused outcome is compared with the
  replaced version's recorded rate on the same kind of task; the comparison is evidence on the capability.
- **Persistence across runs** (decision D1): promotions live in the project journal, so a Continue keeps them; a new
  project starts from the built-ins.
- **Isolation first:** self-built providers run only through T4-MM's isolated host.

## Migration steps

1. Certification on submission; certified-version decision in the Observatory (T3-CH).
2. The promoter actor and its authority in the kernel (provenance-scoped grant).
3. Post-promotion evaluation evidence.
4. The promoter's rule; operator revert path.
5. Persistence decision applied and tested.
6. With T4-FN: the loop's own provider goes through all of it.

## Dependencies

- **T4-MM** (blocking for step 6): self-built providers run isolated.
- **T4-FN** for step 6's input.

## Acceptance tests

| Test | Proves | Fails today? |
|---|---|---|
| A submitted proposal is certified without a further request | T3-CH | Yes |
| The promoter can promote a self-built certified version and cannot promote an externally proposed one (kernel) | Scoped in-loop authority | Yes (no promoter) |
| A promoted version that falls behind on post-promotion evaluation is withdrawn by the promoter; the decision and its evidence are in the journal and on the review list | Closed loop with review | Yes |
| The operator reverts an in-loop promotion | After-the-fact control | Yes |
| A Continue keeps the active version; a new project starts from the built-ins | Persistence as decided | Undecided today |
| End to end with T4-FN: a loop-built provider proposed, certified, promoted in the loop, selected, evaluated, kept or withdrawn, with no operator step | The complete flow | Yes |

## Decisions (open until 2026-12-15; each recommended option accepted by the user)

- **D1, persistence:** promotions per project journal (recommended: a Continue keeps what the project learned; a
  new project is not affected) or global across projects.
- **D2, the promoter's withdrawal window:** how many attempts before post-promotion evaluation may withdraw
  (recommended: relative to the run, as the project sets thresholds elsewhere -- e.g. the replaced version's recorded
  attempt count on the same task kind, not a fixed number).

## Log

- 2026-12-15: written.
- 2026-12-15: the user accepted every recommended option of this design's open decisions ("Yes", on the index's table).
