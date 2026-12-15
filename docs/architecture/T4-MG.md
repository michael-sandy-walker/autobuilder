# T4-MG design: the acceptance rule is a kernel policy, not the caller's

Written 2026-12-15 at `8e39fd16` under M-J. Requirement R6 of [the reconciliation](../architecture-reconciliation.md),
audit row D. Review section 2.D.

## What is there now

`JournalAcceptance.submit` records the evaluation as `MutationEvaluationObserved`, then builds a fresh
`KernelSubmissionService` for that one call with an empty `RegisteredPolicyEngine` and an `AcceptMutationHandler`
whose evaluator is a lambda: legacy goal still active, evidence matching the candidate, then
`LegacyMutationEvidence.evaluate` -- a compiled probe, no defect-finding heuristic voting REJECTED, and acceptance by
a better test delta, a supporting gate measurement, or `HeuristicNegotiator.mutationStateFromOpinions` (weighted
vote: top verdict's mean confidence >= 0.6 and margin >= 0.15) over the recorded opinions. The rule is right; its
home is wrong: the kernel decides with whatever rule the caller hands it.

## Target design

- **Typed evidence:** the recorded evaluation carries the model outcome, each heuristic opinion (name, verdict,
  confidence, defect finding, rationale), the build result, the test delta and the gate measurement as kernel
  evidence types (`kernel/domain/evidence`), not `analysis` types.
- **One registered policy:** `MutationAcceptancePolicy` in the kernel, registered once in the project kernel's
  `RegisteredPolicyEngine`, evaluated by `AcceptMutationHandler` for every acceptance. It holds today's rule
  unchanged (the vote thresholds become the policy's parameters, recorded in the journal with each acceptance as
  `evaluatedPolicies`).
- **One submission path:** `JournalAcceptance` submits through the project's `KernelSubmissionService`, not one it
  builds; it supplies evidence, never a rule.
- **Separate contracts:** evaluator (`EvaluationCapability`, exists), verifier (build/test/boot gates -> a
  `VerificationCapability` returning measurements), integrator (`MergeCapability`, exists) and publisher
  (`KernelArtifactPublisher`) each behind its own contract; a test substitutes each.
- `MutationAcceptanceState` on the cycle context becomes the projection of the journal's decision.
- The application's `HeuristicNegotiator` keeps producing opinions and the score adjustment; its vote moves to the
  policy (one implementation; the application calls the kernel's for its own preview, if it needs one).

## Migration steps

1. Kernel evidence types for opinions, build, test delta and gate measurement; `MutationEvaluationObserved` carries
   them (codec version bump; old events read through the existing codec).
2. `MutationAcceptancePolicy` in the kernel with today's rule; a parity test replays every recorded acceptance in
   the archived journals and gets the same decision.
3. `JournalAcceptance` submits through the project kernel's service; `LegacyMutationEvidence.evaluate` and the
   per-call service are deleted.
4. `HeuristicNegotiator.mutationStateFromOpinions` removed; callers use the policy.
5. `VerificationCapability` for the gates' measurements; substitution tests for evaluator, verifier, integrator,
   publisher.
6. The context's acceptance state set only from the journal.

## Dependencies

- T4-MN (contracts module holds the evidence types' consumers; not blocking).
- T4-ME (the capability catalogue lists `VerificationCapability`).

## Acceptance tests

| Test | Proves | Fails today? |
|---|---|---|
| An acceptance submitted with evidence that fails the registered policy is refused, whatever the submitting adapter would allow | The rule is the kernel's | Yes (the rule is the caller's) |
| Every acceptance and refusal in the archived project journals replays to the same decision under the policy | Behaviour unchanged | -- (new) |
| `evaluatedPolicies` of an accepted mutation names the policy and its parameters | The decision records its rule | Yes |
| Evaluator, verifier, integrator and publisher each replaced by a test implementation through its contract | Separately replaceable | Partly (evaluator, merge exist) |
| No class outside the projection sets `MutationAcceptanceState` (bytecode) | One decider | Yes |
| Frozen-state sweep, T4-MA drivers, a field run | Behaviour preserved | -- |

## Decisions (open until 2026-12-15; each recommended option accepted by the user)

- **D1:** move the vote thresholds into the journal as policy parameters (a change to them is then a governed
  change, T4-MP) or keep them as code constants of the policy. Recommended: parameters in the journal -- it is what
  lets T4-MP govern them later.

## Log

- 2026-12-15: written; corrects the reopening entry's first reading (the kernel does re-check; the rule is the caller's).
- 2026-12-15: the user accepted every recommended option of this design's open decisions ("Yes", on the index's table).
