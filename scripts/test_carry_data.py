#!/usr/bin/env python3
"""T4-FI: what a carry-through's stated check reads outside src/ is copied into the cut with its checksums, refused when
missing or too large, kept out of the patch, and put into the whole-repository trees the conclusion runs on."""
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import carry_case as cut  # noqa: E402
import carry_conclude as conclude  # noqa: E402


def write(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    open(path, 'w').write(text)


class CarryDataTest(unittest.TestCase):

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = self.tmp.name
        write(os.path.join(self.root, 'data/run/archive/cycle-1/app/pom.xml'), '<artifactId>app</artifactId>\n')
        write(os.path.join(self.root, 'data/run/mutations/cycle-2/app/pom.xml'), '<artifactId>other</artifactId>\n')
        write(os.path.join(self.root, 'data/run/logs/big.log'), 'x' * 300_000)
        self.saved = cut.ROOT, conclude.ROOT
        cut.ROOT = conclude.ROOT = self.root

    def tearDown(self):
        cut.ROOT, conclude.ROOT = self.saved
        self.tmp.cleanup()

    def test_a_missing_path_one_outside_the_repository_one_under_src_and_too_much_data_are_refused(self):
        self.assertEqual(cut.check_data(['data/run/archive/cycle-9'], 5),
                         'the stated check reads data/run/archive/cycle-9, which does not exist')
        self.assertIn('not a path inside the repository', cut.check_data(['../elsewhere'], 5))
        self.assertIn('under src/', cut.check_data(['src/main/java'], 5))
        self.assertIn('more than the 0.1 MB a copy holds', cut.check_data(['data/run'], 0.1))
        self.assertIsNone(cut.check_data(['data/run/archive/cycle-1', 'data/run/mutations/cycle-2/app/pom.xml'], 0.1))

    def test_the_named_paths_are_copied_with_their_checksums_and_the_conclusion_leaves_them_out_of_the_patch(self):
        sel = {'acceptance_check': {'data': ['data/run/archive/cycle-1/', 'data/run/mutations/cycle-2/app/pom.xml']}}
        b = os.path.join(self.root, 'data', 'case', 'bootstrap')
        os.makedirs(os.path.join(b, 'module'))
        self.assertEqual(cut.copy_data(cut.data_paths(sel), b), 2)
        recorded = conclude.check_data('case')
        self.assertEqual(sorted(recorded), ['src/test/resources/data/run/archive/cycle-1/app/pom.xml',
                                            'src/test/resources/data/run/mutations/cycle-2/app/pom.xml'])
        # the run's final tree: the data as the cut placed it, and one test the run added
        final, pinned = os.path.join(self.root, 'final'), os.path.join(self.root, 'pinned')
        conclude.place_data('case', final)
        write(os.path.join(final, 'src/test/java/x/ReadsTest.java'), 'class ReadsTest {}\n')
        os.makedirs(pinned)
        patch, changes = conclude.patch_of(pinned, final, [], recorded)
        self.assertEqual(changes['added'], ['src/test/java/x/ReadsTest.java'])
        self.assertTrue(conclude.data_holds(recorded, final))
        self.assertFalse(conclude.data_holds(recorded, pinned))
        conclude.place_data('case', pinned)
        self.assertTrue(conclude.data_holds(recorded, pinned))
        # a file the run changed no longer holds its recorded checksum
        write(os.path.join(final, 'src/test/resources/data/run/archive/cycle-1/app/pom.xml'), 'changed\n')
        self.assertFalse(conclude.data_holds(recorded, final))

    def test_the_seed_names_where_the_data_is_and_a_selection_without_data_says_nothing_of_it(self):
        sel = {'acceptance_check': {'instrument': 'test', 'what': 'w', 'tree': 't', 'data': ['data/run/archive/cycle-1']}}
        text = cut.seed(sel, '- [ ] **T1-AA: x**', ['src/main/java/x/A.java'])
        self.assertIn('    src/test/resources/data/run/archive/cycle-1\n', text)
        self.assertNotIn('src/test/resources', cut.seed({'acceptance_check': {}}, '- [ ] **T1-AA: x**',
                                                        ['src/main/java/x/A.java']))


    def test_the_protected_paths_hold_each_data_path_a_folder_as_a_glob_a_file_as_itself(self):
        sel = {'attempt': 'a', 'files': ['src/main/java/x/A.java'],
               'acceptance_check': {'data': ['data/run/archive/cycle-1', 'data/run/mutations/cycle-2/app/pom.xml']}}
        b = os.path.join(self.root, 'data', 'case', 'bootstrap')
        os.makedirs(os.path.join(b, 'module'))
        before = type('Tree', (), {'paths': ['src/test/java/x/ATest.java']})()
        cut.write_lists(b, 'T1-AA', sel, ['src/main/java/x/A.java'], ['src/test/java/x/ATest.java'], before)
        lines = open(os.path.join(b, 'protected-paths.txt')).read().splitlines()
        self.assertIn('src/test/java/x/ATest.java', lines)
        self.assertIn('src/test/resources/data/run/archive/cycle-1/**', lines)
        self.assertIn('src/test/resources/data/run/mutations/cycle-2/app/pom.xml', lines)
        # without data, nothing about it is written
        cut.write_lists(b, 'T1-AA', {'attempt': 'a', 'files': []}, [], [], before)
        self.assertNotIn('resources', open(os.path.join(b, 'protected-paths.txt')).read())

    def test_the_prepared_module_holds_the_data_in_its_test_resources(self):
        import shutil, subprocess
        here = os.path.dirname(os.path.abspath(__file__))
        os.makedirs(os.path.join(self.root, 'scripts'))
        shutil.copy2(os.path.join(here, 'prepare_module_change.sh'), os.path.join(self.root, 'scripts'))
        b = os.path.join(self.root, 'data', 'case', 'bootstrap')
        write(os.path.join(b, 'origin-rev'), 'HEAD\n')
        write(os.path.join(b, 'module', 'files.txt'), '# no source files\n')
        write(os.path.join(b, 'module', 'pom.xml'), '<project/>\n')
        write(os.path.join(b, 'module', 'README.md'), '# case\n')
        cut.copy_data(['data/run/archive/cycle-1'], b)
        dest = os.path.join(self.root, 'tree')
        r = subprocess.run([os.path.join(self.root, 'scripts', 'prepare_module_change.sh'), 'case', dest],
                           capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertTrue(conclude.data_holds(conclude.check_data('case'), dest))
        self.assertTrue(os.path.isfile(os.path.join(dest, 'src/test/resources/data/run/archive/cycle-1/app/pom.xml')))


if __name__ == '__main__':
    unittest.main()
