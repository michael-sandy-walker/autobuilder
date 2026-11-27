#!/usr/bin/env python3
"""T4-FG rules 4 and 5: the evidence of a carry-through, taken on the run's FINAL tree and on Autobuilder's whole tree
at the pinned commit -- never on a checkpoint or a preserved copy.

  1. the final module tree from the run archive (artifact-src.tar.gz), the pinned tree from git (`git archive`);
  2. the patch: every file under src/ of the final tree that differs from the pinned commit, is new, or is a module
     file the run removed -- written as carry.patch and checked with `git apply --check` on a fresh pinned tree;
  3. the full suite on the pinned tree and on the patched tree; regressions are the cases that pass on the first and
     fail on the second (computed here, not read from anyone's report of them);
  4. the check the selection stated: for a test, every case of the test classes the patch ADDS, on the patched tree.
     A replay or a field run is not something this step can run; it says so, and the ticket is not closed on it.

Writes evidence.json in the attempt directory; CarryCommand conclude decides from it. Nothing here writes to the
repository's working tree.

usage: carry_conclude.py <attempt dir> <case name> <run stamp>
"""
import difflib, glob, json, os, re, shutil, subprocess, sys, tarfile, xml.etree.ElementTree as ET

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
# CARRY_ARCHIVE / CARRY_SUITE_TEST: for a dry run only -- another archive, and a -Dtest filter instead of the full
# suite. The evidence records both when set, so a filtered run can never pass for a full one.
ARCHIVE = os.environ.get('CARRY_ARCHIVE') or os.path.expanduser('~/.autobuilder/run-archive')
SUITE_FILTER = os.environ.get('CARRY_SUITE_TEST')


def git(*args, cwd=ROOT):
    return subprocess.check_output(['git', '-C', cwd, *args]).decode()


def pinned_tree(rev, dest):
    """The repository at <rev>, submodules included: `git archive` leaves a submodule's directory empty, so the full
    suite's PythonTestsTest[observatory] found no tests and failed on every commit (attempt 2026-11-27_01-15-03).
    Each submodule is filled from its own repository at the commit <rev> records for it; one that does not have
    that commit stops the conclusion rather than running the suite on a tree the pinned revision never had."""
    os.makedirs(dest)
    archive_into(ROOT, rev, dest)
    for line in git('ls-tree', '-r', rev, cwd=ROOT).splitlines():
        meta, path = line.split('\t', 1)
        mode, kind, sha = meta.split()
        if kind != 'commit':
            continue
        repo = os.path.join(ROOT, path)
        target = os.path.join(dest, path)
        os.makedirs(target, exist_ok=True)
        archive_into(repo, sha, target)


def archive_into(repo, rev, dest):
    p = subprocess.Popen(['git', '-C', repo, 'archive', rev], stdout=subprocess.PIPE)
    untarred = subprocess.call(['tar', '-x', '-C', dest], stdin=p.stdout)
    if p.wait() != 0 or untarred != 0:
        raise SystemExit(f'CARRY-CONCLUDE: cannot archive {repo} at {rev}')


def sources(tree):
    out = {}
    for base in ('src/main/java', 'src/test/java', 'src/main/resources', 'src/test/resources'):
        for f in glob.glob(os.path.join(tree, base, '**', '*'), recursive=True):
            if os.path.isfile(f):
                out[os.path.relpath(f, tree).replace(os.sep, '/')] = f
    return out


def read(path):
    with open(path, encoding='utf-8', errors='replace') as f:
        return f.read()


def check_data(case):
    """T4-FI: the data the stated check reads, as the cut recorded it: {path under the tree: sha-256}."""
    f = os.path.join(ROOT, 'data', case, 'bootstrap', 'module', 'data.sha256')
    if not os.path.isfile(f):
        return {}
    return {l[66:].strip(): l[:64] for l in open(f) if len(l) > 66}


def place_data(case, tree):
    """The check's data into a whole-repository tree, where the module had it: a test the run wrote reads it there."""
    src = os.path.join(ROOT, 'data', case, 'bootstrap', 'module', 'data')
    if os.path.isdir(src):
        shutil.copytree(src, os.path.join(tree, 'src', 'test', 'resources'), dirs_exist_ok=True)


def data_holds(recorded, tree):
    """Whether every file of the check's data is in the tree with the checksum the cut recorded."""
    import hashlib
    for rel, sha in recorded.items():
        p = os.path.join(tree, rel)
        if not os.path.isfile(p) or hashlib.sha256(open(p, 'rb').read()).hexdigest() != sha:
            return False
    return True


def patch_of(pinned, final, module_files, data=()):
    """The unified diff from the pinned commit to the run's final tree, over src/ only; the check's data is not part of
    the change (T4-FI)."""
    fin = {k: v for k, v in sources(final).items() if k not in data}
    changes, chunks = {'modified': [], 'added': [], 'removed': []}, []
    for rel in sorted(fin):
        old = os.path.join(pinned, rel)
        new_text = read(fin[rel])
        if os.path.isfile(old):
            old_text = read(old)
            if old_text == new_text:
                continue
            changes['modified'].append(rel)
            chunks += difflib.unified_diff(old_text.splitlines(True), new_text.splitlines(True), 'a/' + rel, 'b/' + rel)
        else:
            changes['added'].append(rel)
            chunks.append(f'diff --git a/{rel} b/{rel}\nnew file mode 100644\n')
            chunks += difflib.unified_diff([], new_text.splitlines(True), '/dev/null', 'b/' + rel)
    for rel in sorted(module_files):
        if rel.startswith('src/') and rel not in fin and os.path.isfile(os.path.join(pinned, rel)):
            changes['removed'].append(rel)
            chunks.append(f'diff --git a/{rel} b/{rel}\ndeleted file mode 100644\n')
            chunks += difflib.unified_diff(read(os.path.join(pinned, rel)).splitlines(True), [], 'a/' + rel, '/dev/null')
    text = ''.join(c if c.endswith('\n') else c + '\n\\ No newline at end of file\n' for c in chunks)
    return text, changes


def suite(tree, log):
    env = dict(os.environ, MAVEN_OPTS='-Xmx1g')
    with open(log, 'w') as out:
        cmd = ['mvn', '-B', '-q', '-o', 'test', '-DargLine=-Xmx3g']
        if SUITE_FILTER:
            cmd += ['-Dtest=' + SUITE_FILTER, '-Dsurefire.failIfNoSpecifiedTests=false']
        code = subprocess.call(cmd, cwd=tree, stdout=out,
                               stderr=subprocess.STDOUT, env=env)
    cases = {}
    for f in glob.glob(os.path.join(tree, 'target', 'surefire-reports', 'TEST-*.xml')):
        try:
            root = ET.parse(f).getroot()
        except ET.ParseError:
            continue
        for tc in root.iter('testcase'):
            tags = {c.tag for c in tc}
            cases[tc.get('classname', '') + '#' + tc.get('name', '')] = (
                'fail' if tags & {'failure', 'error'} else 'skipped' if 'skipped' in tags else 'pass')
    counts = {k: sum(1 for v in cases.values() if v == k) for k in ('pass', 'fail', 'skipped')}
    return {'exit': code, 'cases': len(cases), **counts}, cases


def main():
    if len(sys.argv) != 4:
        sys.exit('usage: carry_conclude.py <attempt dir> <case name> <run stamp>')
    attempt, case, stamp = sys.argv[1:]
    sel = json.load(open(os.path.join(attempt, 'selection.json')))
    rev = sel['pinned']
    work = os.path.join(attempt, 'conclude')
    shutil.rmtree(work, ignore_errors=True)
    os.makedirs(work)
    carry = os.path.join(ROOT, 'data', case, 'bootstrap', 'carry.json')
    left_out = (json.load(open(carry)).get('left_out_tests') or []) if os.path.isfile(carry) else []
    ev = {'ticket': sel['ticket'], 'decision': sel.get('decision'), 'pinned': rev, 'run': stamp, 'case': case,
          # tests left out of the copy because they fail on it untouched; they still run in both full suites below
          'left_out_of_copy': left_out,
          'graded_tree': f'the final tree of run {stamp} (artifact-src.tar.gz), applied to the pinned commit',
          'acceptance_check': sel.get('acceptance_check')}
    if SUITE_FILTER or os.environ.get('CARRY_ARCHIVE'):
        ev['dry_run'] = {'archive': ARCHIVE, 'suite_filter': SUITE_FILTER}
        ev['error'] = 'a dry run (CARRY_ARCHIVE or CARRY_SUITE_TEST set): not evidence for closing'
    src = os.path.join(ARCHIVE, stamp, 'artifact-src.tar.gz')
    summary = os.path.join(ARCHIVE, stamp, 'summary.txt')
    if os.path.isfile(summary):
        m = re.search(r'^smoke=(.*)$', read(summary), re.M)
        t = re.search(r'^terminal=(.*)$', read(summary), re.M)
        ev['run_terminal'] = t.group(1) if t else None
        ev['run_yardstick_final_tree'] = m.group(1) if m else None
    if not os.path.isfile(src):
        ev['error'] = f'no final tree in the run archive ({src})'
        json.dump(ev, open(os.path.join(attempt, 'evidence.json'), 'w'), indent=2)
        print('CARRY-CONCLUDE: no final tree'); sys.exit(1)
    final = os.path.join(work, 'final')
    os.makedirs(final)
    with tarfile.open(src) as t:
        t.extractall(final, filter='data')
    pinned = os.path.join(work, 'pinned')
    pinned_tree(rev, pinned)
    module = [l.strip() for l in open(os.path.join(ROOT, 'data', case, 'bootstrap', 'module', 'files.txt'))
              if l.strip() and not l.startswith('#')]
    data = check_data(case)
    patch, changes = patch_of(pinned, final, module, data)
    patch_path = os.path.join(attempt, 'carry.patch')
    open(patch_path, 'w').write(patch)
    ev['patch'] = {'path': patch_path, 'bytes': len(patch.encode()), **changes}
    patched = os.path.join(work, 'patched')
    pinned_tree(rev, patched)
    applies = not patch or subprocess.call(['git', 'apply', '--check', patch_path], cwd=patched) == 0
    ev['patch']['applies_to_pinned'] = applies
    if patch and applies:
        subprocess.check_call(['git', 'apply', patch_path], cwd=patched)
    if data:
        # what the check ran on: the cut's copies, in both trees, each file's checksum read back from the run's final
        # tree (unchanged by the run) and from the patched tree
        place_data(case, pinned)
        place_data(case, patched)
        ev['data'] = {'files': len(data), 'paths': (sel.get('acceptance_check') or {}).get('data'),
                      'unchanged_in_final_tree': data_holds(data, final), 'in_patched_tree': data_holds(data, patched)}
    ev['suite_pinned'], before = suite(pinned, os.path.join(work, 'suite-pinned.log'))
    ev['suite_patched'], after = suite(patched, os.path.join(work, 'suite-patched.log'))
    ev['regressions'] = sorted(k for k, v in before.items() if v == 'pass' and after.get(k) in ('fail', None))
    added_classes = sorted({p[len('src/test/java/'):-5].replace('/', '.') for p in changes['added']
                            if p.startswith('src/test/java/') and p.endswith('.java')})
    check = sel.get('acceptance_check') or {}
    instrument = (check.get('instrument') or '').lower()
    own = {k: v for k, v in after.items() if k.split('#')[0] in added_classes}
    ev['check'] = {'instrument': instrument, 'stated': check.get('what'),
                   'runnable_here': instrument.startswith('test'),
                   'test_classes_added': added_classes, 'cases': len(own),
                   'passed': sum(1 for v in own.values() if v == 'pass'),
                   'failed': sorted(k for k, v in own.items() if v != 'pass')}
    json.dump(ev, open(os.path.join(attempt, 'evidence.json'), 'w'), indent=2)
    print(f"CARRY-CONCLUDE: patch {len(changes['modified'])}M/{len(changes['added'])}A/{len(changes['removed'])}D "
          f"applies={applies} pinned={ev['suite_pinned']} patched={ev['suite_patched']} "
          f"regressions={len(ev['regressions'])} check={ev['check']['passed']}/{ev['check']['cases']}")


if __name__ == '__main__':
    main()
