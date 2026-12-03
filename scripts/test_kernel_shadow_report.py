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
                }), encoding="utf-8")
            for id, candidate, accepted in [
                ("different", "other", False),
                ("matched", "proposal", False),
                ("agreeing", "proposal", True),
            ]:
                (directory / f"comparison-{id}.json").write_text(json.dumps({
                    **base, "evaluationId": id, "candidateId": candidate,
                    "kernelAccepted": accepted, "violations": [],
                }), encoding="utf-8")
            report = summarize(directory)

        self.assertEqual(report["evaluations"], 5)
        self.assertEqual(report["evidenceRecorded"], 4)
        self.assertEqual(report["compared"], 2)
        self.assertEqual(report["agreements"], 1)
        self.assertEqual(report["unmatched"], {
            "CANDIDATE_UNMATCHED": 1, "COMPARISON_MISSING": 1, "COMPARISON_MISMATCH": 1,
        })
        self.assertEqual([row["evaluationId"] for row in report["disagreements"]], ["matched"])


if __name__ == "__main__":
    unittest.main()
