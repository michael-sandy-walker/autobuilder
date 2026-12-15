# T4-MK design: one knowledge model with provenance, validity and trust

Written 2026-12-15 at `8e39fd16` under M-J. Requirement R8 of [the reconciliation](../architecture-reconciliation.md),
audit row I. Review sections 3.E, priority 4; proposal section 7. Absorbs T2-FU (trust labels in prompts).

## What is there now

The closed T4-MK left: a consumer map (`docs/knowledge-consumers.md`) of every view the cycle consults; graph reads
declared with `@HistoryRead` (span and use) and filtered to the lineage; investigations naming the tree they read.
The kernel has `Evidence` (type, subject, `evaluatedVersions`, producer, attempt, payload, time) and separate
verification records (`VerificationStatus`: VERIFIED, INVALID, INCONCLUSIVE, REVOKED) -- used today for mutation
evaluations only. Everything else the loop knows (analysis findings, criteria banks, wiring facts, the input
ledger, investigation answers, graph history, the model's interpretations) has its own shape and no common answer
to "why does Autobuilder believe this, where from, when was it true, what would invalidate it".

## Target design

- **`KnowledgeItem`**, the one shape every consulted fact takes: `kind` (the review's list: user requirement,
  execution observation, model interpretation, historical decision, verified fact, rejected hypothesis, derived
  conclusion, external information, capability evidence), `claim` (text or typed payload), `source` (actor,
  capability version, attempt), `lineage` (project, run), `observedAt`, `validFor` (the artifact versions it was
  observed on; empty = not tied to the tree), `trust` (derived, below), `verification` (status and the evidence that
  verified or refuted it), `dependsOn` (other items), `supersededBy` / `contradicts`.
- **Three homes, stated per kind:** authoritative decisions stay journal events; evidence (observations,
  measurements, verifications) is kernel `Evidence` in the journal's content store; derived knowledge (findings,
  interpretations, conclusions) lives in a project knowledge store (append-only NDJSON under `meta/knowledge/`,
  projected into the graph). The graph stays a view and history, not a source.
- **Trust is computed, not asserted:** a model interpretation is `UNVERIFIED` until a verification record links it to
  evidence; an item whose `validFor` versions are no longer the published ones is `STALE`; a superseded item is
  `SUPERSEDED`. No path turns an item into a verified fact except a verification record (negative test).
- **Consumers read through one `KnowledgeView`** with a filter (kind, trust, validity); the consumer map is
  regenerated from it.
- **Prompts label each knowledge block** with its kind, source and trust (T2-FU's DoD, measured on recorded prompts
  under the prompt-audit rule).
- **"Why" query:** `GET /knowledge/{id}/why` returns the item, its source, its evidence chain and what would
  invalidate it.

## Migration steps

1. `KnowledgeItem` and the store; the input ledger and investigation answers write into it first (both already
   carry provenance).
2. Analysis findings (`WiringFactsAnalyzer` and peers) and criteria banks (with T4-MD's `CriteriaLedger`).
3. Trust computation and staleness against the published versions.
4. `KnowledgeView` for every consumer in the consumer map; the per-source readers become adapters behind it.
5. Prompt labels (T2-FU).
6. The "why" query and the Observatory view.

## Dependencies

- T4-MD step 5 (`CriteriaLedger` writes knowledge items).
- T4-MG step 1 (evidence types) -- shared kernel evidence vocabulary.

## Acceptance tests

| Test | Proves | Fails today? |
|---|---|---|
| For any item a consumer reads, the "why" query returns source, lineage, observation time, validity and verification | The four questions answered | Yes |
| A model interpretation cannot reach trust VERIFIED without a verification record (kernel or store refuses) | No silent promotion | Yes (no trust model) |
| An item observed on an older revision is served as STALE or not at all, per consumer filter, after a publication changes its files | Validity tied to versions | Yes |
| Items from another lineage are never served (existing isolation tests moved onto the view) | Isolation | No (passes; kept) |
| Planner and evolution prompts label every knowledge block with kind, source and trust (on recorded prompts) | T2-FU | Yes |
| Prompt size measured before and after on recorded prompts (`scripts/prompt_block_report.py`) | The labels' cost is known | -- |

## Decisions (open until 2026-12-15; each recommended option accepted by the user)

- **D1:** the derived-knowledge store: file-backed NDJSON per project projected into the graph (recommended:
  portable with the project, like the journal) or the graph as the source.

## Log

- 2026-12-15: written.
- 2026-12-15: the user accepted every recommended option of this design's open decisions ("Yes", on the index's table).
