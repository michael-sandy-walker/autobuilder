#!/usr/bin/env python3
"""
Tests for nudges.py's watcher replacement. Pure stdlib: run with `python3 scripts/test_nudges.py`.

A watcher replaces only the watchers its own Claude Code process started (an ended session's, after /clear);
a watcher another Claude Code process started belongs to a session still open elsewhere and is left alone.
"""
import importlib.util
import os
import subprocess
import sys
import time
import unittest

_spec = importlib.util.spec_from_file_location("nudges", os.path.join(os.path.dirname(__file__), "nudges.py"))
nudges = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(nudges)


class SupersededTest(unittest.TestCase):
    def test_only_watchers_of_the_same_claude_process_are_replaced(self):
        self.assertEqual(nudges.superseded("100", {11: "100", 12: "200", 13: "100", 14: None}), [11, 13])

    def test_without_a_claude_process_nothing_is_replaced(self):
        self.assertEqual(nudges.superseded(None, {11: "100", 12: None}), [])


class ReplaceEarlierWatchersTest(unittest.TestCase):
    """Real processes named like watchers, so /proc is read as the script reads it."""

    def _fake_watcher(self, claude_pid):
        code = "import time; time.sleep(60)"
        env = dict(os.environ, CLAUDE_PID=claude_pid)
        # argv ends like a watcher's: ... nudges.py --wait
        return subprocess.Popen([sys.executable, "-c", code, "nudges.py", "--wait"], env=env)

    def test_stops_this_processs_earlier_watcher_and_leaves_another_processs_alone(self):
        mine, other = self._fake_watcher("424242"), self._fake_watcher("434343")
        try:
            time.sleep(0.2)
            saved = os.environ.get("CLAUDE_PID")
            os.environ["CLAUDE_PID"] = "424242"
            try:
                stopped = nudges.replace_earlier_watchers()
            finally:
                if saved is None:
                    os.environ.pop("CLAUDE_PID")
                else:
                    os.environ["CLAUDE_PID"] = saved
            self.assertEqual(stopped, [mine.pid])
            self.assertEqual(mine.wait(timeout=5), -15)
            self.assertIsNone(other.poll())
        finally:
            for p in (mine, other):
                if p.poll() is None:
                    p.kill()
                p.wait()


if __name__ == "__main__":
    unittest.main()
