#!/usr/bin/env python3
"""The conclusion's pinned tree carries each submodule at the commit the pinned revision records for it (attempt
2026-11-27_01-15-03: without it the full suite's PythonTestsTest[observatory] failed on every commit)."""
import os
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import carry_conclude as conclude  # noqa: E402


def sh(cwd, *args):
    return subprocess.check_output(args, cwd=cwd, stderr=subprocess.STDOUT).decode().strip()


def commit(repo, path, text, msg):
    full = os.path.join(repo, path)
    os.makedirs(os.path.dirname(full) or repo, exist_ok=True)
    open(full, 'w').write(text)
    sh(repo, 'git', 'add', '-A')
    sh(repo, 'git', '-c', 'user.name=t', '-c', 'user.email=t@t', 'commit', '-q', '-m', msg)
    return sh(repo, 'git', 'rev-parse', 'HEAD')


class PinnedTreeTest(unittest.TestCase):

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = os.path.join(self.tmp.name, 'root')
        os.makedirs(self.root)
        sh(self.root, 'git', 'init', '-q')
        commit(self.root, 'src/A.java', 'class A {}\n', 'parent')
        sub = os.path.join(self.root, 'tool')
        os.makedirs(sub)
        sh(sub, 'git', 'init', '-q')
        self.old = commit(sub, 'test_tool.py', 'OLD\n', 'sub 1')
        # the parent records the submodule's first commit as a gitlink
        sh(self.root, 'git', 'update-index', '--add', '--cacheinfo', '160000,' + self.old + ',tool')
        sh(self.root, 'git', '-c', 'user.name=t', '-c', 'user.email=t@t', 'commit', '-q', '-m', 'link')
        self.rev = sh(self.root, 'git', 'rev-parse', 'HEAD')
        commit(sub, 'test_tool.py', 'NEW\n', 'sub 2')  # the submodule moved on after the pinned revision
        self.saved = conclude.ROOT
        conclude.ROOT = self.root

    def tearDown(self):
        conclude.ROOT = self.saved
        self.tmp.cleanup()

    def test_a_submodule_is_filled_at_the_commit_the_pinned_revision_records(self):
        dest = os.path.join(self.tmp.name, 'pinned')
        conclude.pinned_tree(self.rev, dest)
        self.assertEqual(open(os.path.join(dest, 'src/A.java')).read(), 'class A {}\n')
        self.assertEqual(open(os.path.join(dest, 'tool/test_tool.py')).read(), 'OLD\n')

    def test_a_submodule_without_the_recorded_commit_stops_the_conclusion(self):
        sub = os.path.join(self.root, 'tool')
        sh(sub, 'git', 'checkout', '-q', '--orphan', 'fresh')
        sh(sub, 'git', '-c', 'user.name=t', '-c', 'user.email=t@t', 'commit', '-q', '-m', 'fresh')
        sh(sub, 'git', 'branch', '-q', '-D', 'master' if 'master' in sh(sub, 'git', 'branch') else 'main')
        sh(sub, 'git', 'reflog', 'expire', '--expire=now', '--all')
        sh(sub, 'git', 'gc', '-q', '--prune=now')
        with self.assertRaises(SystemExit):
            conclude.pinned_tree(self.rev, os.path.join(self.tmp.name, 'pinned2'))


if __name__ == '__main__':
    unittest.main()
