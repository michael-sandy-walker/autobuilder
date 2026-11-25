#!/usr/bin/env python3
"""M-H's tool: archived records are listed (once), open topics are numbered, a batch writes all or nothing."""
import json
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import review_decisions as rd  # noqa: E402


def write(path, rows):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w") as f:
        for r in rows:
            f.write(json.dumps(r) + "\n")


class ReviewDecisionsTest(unittest.TestCase):

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        t = self.tmp.name
        self.root, self.archive = os.path.join(t, "repo"), os.path.join(t, "archive")
        live = {"id": "2026-11-22_10-00-00#1", "at": "2026-11-22T10:00:00Z", "kind": "DRAFT_CHECKED", "on": "live one"}
        write(os.path.join(self.root, "data", "proj", "meta", "decisions.ndjson"), [live])
        # the run archive holds a copy of the live record and a run whose project state is gone
        write(os.path.join(self.archive, "2026-11-22_10-00-00", "decisions.ndjson"), [live])
        open(os.path.join(self.archive, "2026-11-22_10-00-00", "target.txt"), "w").write("proj\n")
        gone = {"id": "2026-11-22_12-00-00#1", "at": "2026-11-22T12:00:00Z", "kind": "DRAFT_CHECKED", "on": "moved aside"}
        write(os.path.join(self.archive, "2026-11-22_12-00-00", "decisions.ndjson"), [gone])
        open(os.path.join(self.archive, "2026-11-22_12-00-00", "target.txt"), "w").write("target=proj\ntoycase=proj v1\nbuild=abc\n")

    def tearDown(self):
        self.tmp.cleanup()

    def test_an_archived_record_is_listed_and_a_copy_of_a_live_one_only_once(self):
        topics = rd.open_topics(self.root, self.archive)
        self.assertEqual([d["entry"]["on"] for d in topics], ["live one", "moved aside"])
        self.assertEqual(topics[0]["project"], "proj")
        self.assertEqual(topics[1]["project"], "proj (archive 2026-11-22_12-00-00)")

    def test_a_review_of_an_archive_only_entry_is_appended_beside_that_copy(self):
        rd.review("2026-11-22_12-00-00#1", "AGREE", "fine", "s", root=self.root, archive=self.archive)
        beside = os.path.join(self.archive, "2026-11-22_12-00-00", "decision-reviews.ndjson")
        self.assertEqual(rd.lines(beside)[0]["decision"], "2026-11-22_12-00-00#1")
        self.assertEqual([d["entry"]["on"] for d in rd.open_topics(self.root, self.archive)], ["live one"])

    def test_a_batch_with_one_bad_line_writes_nothing_and_names_every_problem(self):
        rows = [{"decision": "2026-11-22_10-00-00#1", "assessment": "agree", "reason": "ok"},
                {"decision": "2026-11-22_12-00-00#1", "assessment": "MAYBE", "reason": "?"},
                {"decision": "nope#1", "assessment": "AGREE", "reason": "x"}]
        with self.assertRaises(SystemExit) as e:
            rd.batch(rows, "s", root=self.root, archive=self.archive)
        self.assertIn("line 2", str(e.exception))
        self.assertIn("line 3 (nope#1): no decision nope#1", str(e.exception))
        self.assertEqual(len(rd.open_topics(self.root, self.archive)), 2)

    def test_a_dry_batch_checks_and_writes_nothing_and_a_real_one_writes_all_with_who_decided(self):
        rows = [{"decision": "2026-11-22_10-00-00#1", "assessment": "AGREE", "reason": "ok"},
                {"decision": "2026-11-22_12-00-00#1", "assessment": "QUESTION", "reason": "why?",
                 "reviewer": "operator"}]
        dry = rd.batch(rows, "operator, accepting s's recommendation", root=self.root, archive=self.archive, dry_run=True)
        self.assertEqual(len(dry), 2)
        self.assertEqual(len(rd.open_topics(self.root, self.archive)), 2)
        done = rd.batch(rows, "operator, accepting s's recommendation", root=self.root, archive=self.archive)
        self.assertEqual([r["reviewer"] for r in done], ["operator, accepting s's recommendation", "operator"])
        self.assertEqual(rd.open_topics(self.root, self.archive), [])
        with self.assertRaises(SystemExit) as e:
            rd.batch(rows[:1], "s", root=self.root, archive=self.archive)
        self.assertIn("already reviewed", str(e.exception))


    def test_a_revision_is_appended_beside_the_review_it_revises_which_stays(self):
        first = rd.review("2026-11-22_10-00-00#1", "AGREE", "ok", "operator", root=self.root, archive=self.archive)
        second = rd.review("2026-11-22_10-00-00#1", "DISAGREE", "on a second look, wrong", "operator",
                           root=self.root, archive=self.archive, revises=first["at"])
        d = [x for x in rd.load(self.root, self.archive) if x["entry"]["id"] == "2026-11-22_10-00-00#1"][0]
        self.assertEqual([r["assessment"] for r in d["reviews"]], ["AGREE", "DISAGREE"])
        self.assertEqual(d["reviews"][1]["revises"], first["at"])
        self.assertEqual(second["revises"], first["at"])
        with self.assertRaises(SystemExit) as e:
            rd.review("2026-11-22_10-00-00#1", "AGREE", "x", "o", root=self.root, archive=self.archive, revises="never")
        self.assertIn("no review at never", str(e.exception))


    def test_the_operators_own_finding_is_not_a_topic_but_what_was_made_of_it_is(self):
        write(os.path.join(self.root, ".claude-memory", "decisions.ndjson"), [
            {"id": "x#1", "at": "2026-11-23T17:00:00Z", "kind": "OPERATOR_FINDING", "on": "an idea"},
            {"id": "T4-ZZ#1", "at": "2026-11-23T17:01:00Z", "kind": "TICKET_CREATED", "on": "T4-ZZ", "follows": "x#1"}])
        ids = [d["entry"]["id"] for d in rd.open_topics(self.root, self.archive)]
        self.assertNotIn("x#1", ids)
        self.assertIn("T4-ZZ#1", ids)

    def test_a_follow_up_an_investigation_decided_is_a_topic_but_a_mechanical_one_is_not(self):
        # T1-HB: following a review, a retraction or an appended review note is the review carried out; a finding
        # appended to a ticket, a new ticket, or a draft left unfiled after a fresh investigation is Autobuilder's choice
        f = "review of d#1 at 2026-11-23T14:00:00Z"
        write(os.path.join(self.root, ".claude-memory", "decisions.ndjson"), [
            {"id": "T4-A#3", "at": "2026-11-23T18:00:00Z", "kind": "TICKET_RETRACTED", "read": [], "follows": f},
            {"id": "T1-B#4", "at": "2026-11-23T18:01:00Z", "kind": "TICKET_CHANGED", "read": [], "follows": f},
            {"id": "T1-C#2", "at": "2026-11-23T18:02:00Z", "kind": "TICKET_CHANGED", "read": [], "follows": f,
             "investigated": True},
            {"id": "T4-D#1", "at": "2026-11-23T18:03:00Z", "kind": "TICKET_CREATED", "read": [], "follows": f,
             "investigated": True},
            {"id": "T1-E#2", "at": "2026-11-23T18:04:00Z", "kind": "TICKET_CHANGED", "read": [], "follows": f,
             "investigated": None},
            # written before the field: the shape its path left
            {"id": "T1-GX#5", "at": "2026-11-23T18:05:00Z", "kind": "TICKET_CHANGED", "follows": f,
             "read": [{"source": "digest.txt", "line": 14, "text": "t", "holds": True}]},
            {"id": "T4-F#1", "at": "2026-11-23T18:06:00Z", "kind": "TICKET_CREATED", "read": [], "follows": f}])
        write(os.path.join(self.root, "data", "p", "meta", "decisions.ndjson"), [
            {"id": "s#4", "at": "2026-11-23T18:07:00Z", "kind": "DRAFT_INVESTIGATED", "read": [], "follows": f,
             "investigated": True},
            {"id": "s#5", "at": "2026-11-23T18:08:00Z", "kind": "DRAFT_INVESTIGATED", "read": [], "follows": f,
             "investigated": False}])
        ids = [d["entry"]["id"] for d in rd.open_topics(self.root, self.archive)]
        for topic in ("T1-C#2", "T4-D#1", "T1-GX#5", "T4-F#1", "s#4"):
            self.assertIn(topic, ids)
        for carried_out in ("T4-A#3", "T1-B#4", "T1-E#2", "s#5"):
            self.assertNotIn(carried_out, ids)


if __name__ == "__main__":
    unittest.main()
