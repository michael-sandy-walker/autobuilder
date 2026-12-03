#!/usr/bin/env python3
"""Summarize shadow decision coverage from one run's meta/kernel-shadow directory."""

import argparse
from collections import Counter
import json
from pathlib import Path


def summarize(directory):
    counts = Counter()
    compared_verdicts = Counter()
    originating_gates = Counter()
    unmatched = Counter()
    disagreements = []
    for path in sorted(directory.glob("coverage-*.json")):
        row = json.loads(path.read_text(encoding="utf-8"))
        counts["evaluations"] += 1
        evaluation = row.get("evaluationId")
        if not evaluation:
            unmatched[row["reason"]] += 1
            continue
        counts["evidenceRecorded"] += 1
        comparison = directory / f"comparison-{evaluation}.json"
        if not comparison.is_file():
            unmatched["COMPARISON_MISSING"] += 1
            continue
        decision = json.loads(comparison.read_text(encoding="utf-8"))
        if (
            decision["candidateId"] != row["candidateId"]
            or decision["evaluationId"] != evaluation
            or decision["legacyVerdict"] != row["legacyVerdict"]
        ):
            unmatched["COMPARISON_MISMATCH"] += 1
            continue
        counts["compared"] += 1
        compared_verdicts[row["legacyVerdict"]] += 1
        if row.get("originalCandidateId") and row["originalCandidateId"] != row["candidateId"]:
            counts["comparedAfterRepair"] += 1
        gate = originating_gate(directory, evaluation, row["candidateId"])
        if gate:
            originating_gates[f'{gate["gate"]}:{gate["status"]}'] += 1
        if decision["kernelAccepted"] == (decision["legacyVerdict"] == "ACCEPTED"):
            counts["agreements"] += 1
        else:
            disagreements.append({
                "cycle": row["cycle"],
                "candidateId": row["candidateId"],
                "evaluationId": evaluation,
                "legacyVerdict": decision["legacyVerdict"],
                "kernelAccepted": decision["kernelAccepted"],
                "originatingGate": gate,
                "violations": decision["violations"],
            })
    return {
        **{key: counts[key] for key in ("evaluations", "evidenceRecorded", "compared", "agreements")},
        "comparedByLegacyVerdict": dict(sorted(compared_verdicts.items())),
        "comparedAfterRepair": counts["comparedAfterRepair"],
        "comparedByOriginatingGate": dict(sorted(originating_gates.items())),
        "unmatched": dict(sorted(unmatched.items())),
        "disagreements": disagreements,
    }


def originating_gate(directory, evaluation, candidate):
    report = directory / f"evaluation-{evaluation}.json"
    if report.is_file():
        evidence = json.loads(report.read_text(encoding="utf-8"))
        if evidence["id"] == evaluation and evidence["candidateId"] == candidate:
            return evidence.get("originatingGate")
    return None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, help="one run's meta/kernel-shadow directory")
    args = parser.parse_args()
    if not args.directory.is_dir():
        parser.error(f"not a directory: {args.directory}")
    print(json.dumps(summarize(args.directory), indent=2))


if __name__ == "__main__":
    main()
