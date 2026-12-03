import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from kernel_shadow_report import summarize


class KernelShadowReportTest(unittest.TestCase):
    def test_counts_only_matching_comparisons_and_reports_unmatched_reasons(self):
        with TemporaryDirectory() as temporary:
            directory = Path(temporary)
            base = {"cycle": "cycle-1", "candidateId": "proposal", "legacyVerdict": "ACCEPTED"}
            for id, reason, evaluation in [
                ("a", "CANDIDATE_UNMATCHED", None),
                ("b", "EVIDENCE_RECORDED", "missing"),
                ("c", "EVIDENCE_RECORDED", "different"),
                ("d", "EVIDENCE_RECORDED", "matched"),
                ("e", "EVIDENCE_RECORDED", "agreeing"),
            ]:
                (directory / f"coverage-{id}.json").write_text(json.dumps({
                    **base, "evaluationId": evaluation, "reason": reason,
                    "originalCandidateId": "before-repair" if evaluation == "agreeing" else "proposal",
                    "legacyVerdict": "REJECTED" if evaluation == "agreeing" else "ACCEPTED",
                }), encoding="utf-8")
            for id, candidate, accepted in [
                ("different", "other", False),
                ("matched", "proposal", False),
                ("agreeing", "proposal", False),
            ]:
                (directory / f"comparison-{id}.json").write_text(json.dumps({
                    **base, "evaluationId": id, "candidateId": candidate,
                    "legacyVerdict": "REJECTED" if id == "agreeing" else "ACCEPTED",
                    "kernelAccepted": accepted, "violations": [],
                }), encoding="utf-8")
            (directory / "evaluation-matched.json").write_text(json.dumps({
                "id": "matched", "candidateId": "proposal",
                "originatingGate": {"gate": "package-gate", "status": "UNVERIFIED"},
            }), encoding="utf-8")
            (directory / "evaluation-agreeing.json").write_text(json.dumps({
                "id": "agreeing", "candidateId": "other-proposal",
                "originatingGate": {"gate": "package-gate", "status": "FAILED"},
            }), encoding="utf-8")
            report = summarize(directory)

        self.assertEqual(report["evaluations"], 5)
        self.assertEqual(report["evidenceRecorded"], 4)
        self.assertEqual(report["compared"], 2)
        self.assertEqual(report["agreements"], 1)
        self.assertEqual(report["comparedByLegacyVerdict"], {"ACCEPTED": 1, "REJECTED": 1})
        self.assertEqual(report["comparedAfterRepair"], 1)
        self.assertEqual(report["comparedByOriginatingGate"], {"package-gate:UNVERIFIED": 1})
        self.assertEqual(report["unmatched"], {
            "CANDIDATE_UNMATCHED": 1, "COMPARISON_MISSING": 1, "COMPARISON_MISMATCH": 1,
        })
        self.assertEqual([row["evaluationId"] for row in report["disagreements"]], ["matched"])
        self.assertEqual(report["disagreements"][0]["originatingGate"]["status"], "UNVERIFIED")


if __name__ == "__main__":
    unittest.main()
