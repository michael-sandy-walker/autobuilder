#!/usr/bin/env python3
"""T4-FG rule 2: the copy a carry-through works on -- a change target cut from Autobuilder AT THE PINNED COMMIT around
the files its selection named, in the layout every change target uses (data/<name>/bootstrap/: seed, protected paths,
module/files.txt + pom, origin-rev, yardstick), so scripts/prepare_module_change.sh prepares it and preflight runs it.

The cut is the ladder's (ladder_case.cut_around): the named main files, the main files their closure reaches, and the
existing tests of the cut that reach nothing outside it. Unlike a ladder case there is no specification to give or to
withhold -- the ticket has no commit yet. The loop writes its own tests; the existing ones are protected; the ticket's
own words and the check the selection stated are the seed.

A named file whose closure exceeds --max-closure is not dropped (the ladder drops it): the cut is refused, so the
attempt records that its ticket could not be cut rather than working on a different change.

What the stated check reads outside src/ (the selection's acceptance_check.data, T4-FI: recorded run trees under data/,
untracked, so the commit does not hold them) is copied from disk into bootstrap/module/data/<path>, with each file's
sha-256 in bootstrap/module/data.sha256; prepare_module_change.sh puts it into the module's src/test/resources/<path>,
protected like the existing tests. A named path that does not exist, or more than --max-data-mb of it, refuses the cut.

usage: carry_case.py <selection.json> <name> [--max-closure N] [--max-data-mb M]
exit: 0 cut written, 3 refused (reason on the last line), 2 wrong arguments
"""
import argparse, datetime, json, os, re, shutil, subprocess, sys, tempfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import ladder_harvest as h  # noqa: E402
import ladder_case as lc  # noqa: E402
import toycase_version  # noqa: E402

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..')
ROADMAP = '.claude-memory/roadmap.md'
HEADER = re.compile(r'^- \[(.)\] \*\*(T\d-[A-Z0-9-]+?)(?::|\s)')


def ticket_text(roadmap, tid):
    """The ticket's header and body, as RoadmapWriter.ticketText reads them: to the first line that is neither
    blank nor indented."""
    lines = roadmap.split('\n')
    for i, l in enumerate(lines):
        m = HEADER.match(l)
        if m and m.group(2) == tid:
            end = i
            for j in range(i + 1, len(lines)):
                if not lines[j].strip():
                    continue
                if not lines[j].startswith('  '):
                    break
                end = j
            return '\n'.join(lines[i:end + 1])
    return None


RESOURCES = 'src/test/resources/'


def data_paths(sel):
    """The paths outside src/ the stated check reads, as the selection names them."""
    return [d.strip().rstrip('/') for d in ((sel.get('acceptance_check') or {}).get('data') or [])
            if isinstance(d, str) and d.strip()]


def check_data(paths, max_mb):
    """The reason a cut cannot copy the check's data, or None. Read before anything is written."""
    total = 0
    for d in paths:
        full = os.path.normpath(os.path.join(ROOT, d))
        if os.path.isabs(d) or not full.startswith(os.path.normpath(ROOT) + os.sep):
            return f'the stated check reads {d}, which is not a path inside the repository'
        if d.startswith('src/'):
            return f'the stated check reads {d}, under src/: name it as a file of the change instead'
        if not os.path.exists(full):
            return f'the stated check reads {d}, which does not exist'
        for f in files_of(full):
            total += os.path.getsize(f)
    if total > max_mb * 1024 * 1024:
        return (f'the data the stated check reads is {total / 1024 / 1024:.1f} MB, more than the {max_mb} MB a copy '
                f'holds: name the files inside it the check reads')
    return None


def files_of(full):
    if os.path.isfile(full):
        return [full]
    return sorted(os.path.join(dp, f) for dp, _, fs in os.walk(full) for f in fs)


def copy_data(paths, b):
    """Copies each path into bootstrap/module/data/<path> and writes data.sha256 ('<sha>  src/test/resources/<path>'
    per file). Returns the number of files."""
    import hashlib
    lines = []
    for d in paths:
        src = os.path.join(ROOT, d)
        for f in files_of(src):
            rel = os.path.relpath(f, ROOT).replace(os.sep, '/')
            dest = os.path.join(b, 'module', 'data', rel)
            os.makedirs(os.path.dirname(dest), exist_ok=True)
            shutil.copy2(f, dest)
            lines.append(f"{hashlib.sha256(open(f, 'rb').read()).hexdigest()}  {RESOURCES}{rel}")
    if lines:
        open(os.path.join(b, 'module', 'data.sha256'), 'w').write('\n'.join(sorted(lines, key=lambda l: l[66:])) + '\n')
    return len(lines)


def refuse(reason):
    print(f'CARRY-CUT: refused -- {reason}')
    sys.exit(3)


def seed(sel, ticket, core):
    names = sorted(p.rsplit('/', 1)[1][:-5] for p in core)
    quoted = '\n'.join('    ' + l if l.strip() else '' for l in ticket.split('\n')).rstrip()
    check = sel.get('acceptance_check') or {}
    out = ['  An existing project, adopted, and now asked to change. It is a part of a larger system, cut out with',
           '  everything it needs to build; its existing behaviour is characterised by the tests in src/test/java.',
           '  The change wanted is written in the ticket that asked for it. In the ticket\'s own words:', '',
           quoted, '',
           f"  For orientation: the files expected to change are {', '.join(names)}. Which classes you change is",
           '  yours to decide, within this project.', '',
           '  What will show the change done, as stated before the work began:',
           f"    instrument: {check.get('instrument') or '-'}",
           f"    what it checks: {check.get('what') or '-'}",
           f"    on which tree: {check.get('tree') or '-'}", '']
    data = data_paths(sel)
    if data:
        out += ['  What the check reads outside the source code is in this project, copied at the same paths under',
                '  src/test/resources (read-only, like the existing tests):']
        out += [f'    {RESOURCES}{d}' for d in data]
        out += ['']
    out += [
           '  Write the tests the change needs yourself, beside the existing ones. The existing tests must keep',
           '  passing: they are the operator\'s, and if one of them fails, the code is what is wrong.',
           '  Keep the project\'s packages, classes and naming.', '',
           '  OBJECTIVE: the change the ticket asks for, shown by tests you add, with the whole suite passing.']
    return '\n'.join(out) + '\n'


def main():
    a = argparse.ArgumentParser()
    a.add_argument('selection'); a.add_argument('name')
    a.add_argument('--max-closure', type=int, default=400)
    a.add_argument('--max-data-mb', type=float, default=5)
    o = a.parse_args()
    sel = json.load(open(o.selection))
    if not sel.get('valid'):
        refuse('the selection does not hold')
    rev, tid = sel['pinned'], sel['ticket']
    before = h.Tree(rev)
    roadmap = h.git('show', f'{rev}:{ROADMAP}')
    ticket = ticket_text(roadmap, tid)
    if ticket is None:
        refuse(f'{tid} is not on the roadmap at {rev[:8]}')
    core = [f for f in sel['files'] if f.startswith(h.MAIN)]
    tests_named = [f for f in sel['files'] if f.startswith(h.TEST)]
    if not core:
        refuse('the selection names no main file to change')
    closure = set()
    for p in core:
        if p not in before.paths:
            refuse(f'{p} is not in the tree at {rev[:8]}')
        files, _ = before.closure([before.text(p)])
        if len(files) > o.max_closure:
            refuse(f'{p} reaches {len(files)} files, more than a cut of {o.max_closure} holds')
        closure |= files
    # The named classes' own tests (a test file named after the class, <Name>...Test.java) come along, and the cut
    # grows by the main files they reach. Attempt 2026-11-24_00-17-55 changed PlannerAgent with PlannerAgentTest left
    # out of the copy for one file outside the cut (core/lifecycle/Signal.java): the run never saw the three planner
    # cases its change broke, and the full suite afterwards did. A test that still does not fit the cut's rule (it
    # boots the application, say) stays out as before.
    names = [p.rsplit('/', 1)[1][:-5] for p in core]
    own = [t for t in before.paths if t.startswith(h.TEST) and t.endswith('Test.java')
           and any(t.rsplit('/', 1)[1].startswith(n) for n in names)]
    reached = set()
    for t in own:
        files, _ = before.closure([before.text(t)], tests=True)
        reached |= {f for f in files if f.startswith(h.MAIN)} - closure - set(core)
    if reached:
        files, _ = before.closure([before.text(p) for p in sorted(reached)])
        if len(closure | files | reached) <= o.max_closure:
            closure |= files | reached
            print(f"the cut grows by {len(reached)} main file(s) the named classes' own tests reach: "
                  + ', '.join(sorted(p.rsplit('/', 1)[1] for p in reached)), file=sys.stderr)
        else:
            print(f"the named classes' own tests reach {len(reached)} main file(s) more than a cut of "
                  f"{o.max_closure} holds; they stay out", file=sys.stderr)
    allowed, _, existing = lc.cut_around(before, core, closure, lambda ext: True, ())
    # A test the selection named is kept only when the cut's own rule keeps it: attempt 2026-11-23_03-28-40 named an
    # IT that boots the whole application; the rule left it out, this line added it back without its helper class,
    # and the module's tests did not compile for the whole run.
    for t in tests_named:
        if t not in existing:
            print(f'named by the selection but left out of the cut: {t}', file=sys.stderr)
    data = data_paths(sel)
    problem = check_data(data, o.max_data_mb)
    if problem:
        refuse(problem)
    b = os.path.join(ROOT, 'data', o.name, 'bootstrap')
    if os.path.exists(b):
        refuse(f'{b} exists; a toy case is versioned, never overwritten')
    os.makedirs(os.path.join(b, 'module'))
    copied = copy_data(data, b)
    if data:
        print(f"the check's data: {copied} file(s) from {', '.join(data)} -> {RESOURCES}", file=sys.stderr)
    open(os.path.join(b, 'origin-rev'), 'w').write(rev + '\n')
    write_lists(b, tid, sel, allowed, existing, before)
    open(os.path.join(b, 'module', 'pom.xml'), 'w').write(lc.module_pom(rev, o.name))
    open(os.path.join(b, 'module', 'README.md'), 'w').write(
        f"# {o.name}\n\nA part of Autobuilder, cut out at {rev[:10]} for {tid}: "
        + ', '.join(sorted(p.rsplit('/', 1)[1][:-5] for p in allowed)) + '.\n')
    seed_text = seed(sel, ticket, core)
    open(os.path.join(b, 'seed.txt'), 'w').write(seed_text)
    open(os.path.join(b, 'seed.obligations.txt'), 'w').write(obligations(seed_text, sel))

    open(os.path.join(b, 'yardstick'), 'w').write(
        '# T4-DG: the yardstick this target is scored by. One line: <script> [mode]\n'
        'scripts/smoke_carry_case.sh terminating\n')
    open(os.path.join(b, 'carry.json'), 'w').write(json.dumps(
        {'ticket': tid, 'attempt': sel.get('attempt'), 'decision': sel.get('decision'), 'pinned': rev,
         'rule': sel.get('rule')}, indent=2) + '\n')
    # The cut must start green: it compiles, and its existing tests pass on the untouched copy. A test class that fails
    # there depends on something outside the cut (T4-FG attempt 2026-11-23_18-17-16: PurposeCharacterisationTest reads
    # the repository's data/ folder, red in the copy from the start); it is left out of the copy and listed, and still
    # runs in the full suite on the patched tree afterwards. Anything still failing after that refuses the cut.
    left_out = []
    for round_ in (1, 2):
        problem, failing = baseline(o.name)
        if problem:
            shutil.rmtree(os.path.join(ROOT, 'data', o.name))   # the cut this call just wrote, never an older one
            refuse(f"the cut's own tests do not compile, so a run could not judge any change: {problem}")
        if not failing:
            break
        paths = sorted(h.TEST + c.replace('.', '/') + '.java' for c in failing)
        if round_ == 2 or not set(paths) <= set(existing):
            shutil.rmtree(os.path.join(ROOT, 'data', o.name))
            refuse(f"tests of the cut fail on the untouched copy: {', '.join(sorted(failing))}")
        print(f"left out of the copy, failing on the untouched copy: {', '.join(sorted(failing))}", file=sys.stderr)
        left_out += paths
        existing = [t for t in existing if t not in paths]
        write_lists(b, tid, sel, allowed, existing, before)
    meta = json.load(open(os.path.join(b, 'carry.json')))
    meta['left_out_tests'] = left_out
    open(os.path.join(b, 'carry.json'), 'w').write(json.dumps(meta, indent=2) + '\n')
    # written last, so its digest is of the bootstrap as it stands after any test was left out
    open(os.path.join(b, 'VERSION'), 'w').write('1\n')
    open(os.path.join(b, 'CHANGELOG.md'), 'w').write(
        f"# {o.name}\n\n## v1 -- {datetime.date.today().isoformat()}\n\n- reason: generated by scripts/carry_case.py for "
        f"{tid} (decision {sel.get('decision')}) at {rev[:10]}: {len(core)} named class(es), {len(allowed)} main files, "
        f"{len(existing)} existing tests"
        + (f" ({len(left_out)} left out: they fail on the untouched copy)" if left_out else "")
        + (f"; the check's data: {copied} file(s) from {', '.join(data)}, checksums in module/data.sha256" if data else "")
        + ".\n"
        f"- bootstrap digest: `{toycase_version.digest(o.name)}`\n")
    print(f"CARRY-CUT: {o.name}: {tid} at {rev[:8]}, {len(core)} named, {len(allowed)} main files, "
          f"{len(existing)} existing tests -> {b}")


def obligations(seed_text, sel):
    """The cut's obligations, in the loop's own format (SeedObligationsFile.render), so it reads PRISTINE and the loop's
    generator never replaces it -- as scripts/seed_from_ticket.py writes them for the ladder.

    Why written here (T4-FM, 2026-11-25): left to the model's split, whether the project's own suite was declared the
    authority ('gate: tests') varied from run to run -- carry-t1-gw-11-24-22-07 had it, carry-t1-gx-11-25-02-05 did
    not ('The full suite must pass', unprefixed). Undeclared, nothing ran a change's tests when it was judged
    (EvaluationTestEvidence, TestRegressionHeuristic and the progress check all wait for the declaration), and that run
    accepted twelve rewrites of a test file whose cases failed. The stated check stays a binding line: on the untouched
    copy the suite already passes, so the gate alone would let the goal close before any change."""
    import hashlib
    check = ((sel.get('acceptance_check') or {}).get('what') or '').strip()
    # One line per clause of the seed's OBJECTIVE ('the change the ticket asks for, shown by tests you add, with the
    # whole suite passing'): every obligations file must carry its seed's objective (ObjectiveCoverage).
    lines = ['The change the ticket asks for' + (': ' + ' '.join(check.split()) if check else ''),
             'The change is shown by tests you add beside the existing ones',
             'gate: tests with the whole suite passing',
             "rule: The existing tests are the operator's: do not modify them; add new tests beside them",
             "rule: Keep the project's packages, classes and naming"]
    body = ''.join(l.strip() + '\n' for l in lines if l.strip())
    sha = lambda t: hashlib.sha256(t.encode('utf-8')).hexdigest()
    return ('# Obligations derived from bootstrap/seed.txt, one per line.\n'
            '# Edit freely: a hand-edited file is kept, and reported as yours.\n'
            "# Prefix a line with 'rule:' when it says HOW the work is done rather than something the\n"
            '# result can be checked for: it still guides the work, but never blocks completion.\n'
            "# Prefix a line with 'gate: tests' when the project's own test suite answers it: closure then\n"
            "# takes the test run's verdict instead of asking a model to read the source.\n"
            '# Written by scripts/carry_case.py: the stated check binds, the suite decides (gate: tests).\n'
            f'# seed-sha256: {sha(seed_text)}\n'
            f'# body-sha256: {sha(body)}\n' + body)


def write_lists(b, tid, sel, allowed, existing, before):
    """The cut's file list and its protected tests, written again when tests are left out.

    Protected are the existing tests of the cut AND every other test file at the pinned commit: attempt
    2026-11-24_23-25-43 wrote a file at the path of DiagnosticScanServiceIT -- an existing test the cut left out (it
    boots the application) -- and the patch would have replaced the operator's test with it."""
    # Not every test of the repository: the prompt lists each protected path (599 test files, some 10k tokens). The
    # ones a run would write are in the packages of the files to change, or named by the selection; any other existing
    # test a patch changes still keeps the ticket open at the conclusion (CarryConclusion).
    pkgs = {os.path.dirname(f).replace('src/main/java/', 'src/test/java/', 1) for f in sel.get('files', [])
            if f.startswith('src/main/java/')}
    named = {f for f in sel.get('files', []) if f.startswith('src/test/')}
    others = sorted(t for t in before.paths if t.startswith('src/test/') and t not in existing
                    and (os.path.dirname(t) in pkgs or t in named))
    open(os.path.join(b, 'module', 'files.txt'), 'w').write(
        f"# The cut for {tid} (T4-FG carry-through, attempt {sel.get('attempt')}): main sources around the files the\n"
        f"# selection named and their existing tests, read from git at origin-rev. Generated by scripts/carry_case.py.\n"
        + '\n'.join(allowed + existing) + '\n')
    data = [RESOURCES + d + ('' if os.path.isfile(os.path.join(ROOT, d)) else '/**') for d in data_paths(sel)]
    open(os.path.join(b, 'protected-paths.txt'), 'w').write(
        '# T4-CQ: paths under output/ the loop may not write, one glob per line.\n'
        '# The existing tests are the operator\'s; the loop may ADD tests.\n' + '\n'.join(existing) + '\n'
        + '# and the test files of the repository the cut does not contain: not the loop\'s to write either.\n'
        + '\n'.join(others) + '\n'
        + ('# and the data the stated check reads (T4-FI), copied from the repository at cut time.\n'
           + '\n'.join(data) + '\n' if data else ''))


def baseline(name):
    """The cut prepared once, compiled, and its existing tests run, before any run is spent on it. Returns (the first
    compiler error or '', the test classes with a failing or erroring case)."""
    import glob, xml.etree.ElementTree as ET
    with tempfile.TemporaryDirectory() as tmp:
        tree = os.path.join(tmp, 'tree')
        r = subprocess.run([os.path.join(ROOT, 'scripts', 'prepare_module_change.sh'), name, tree],
                           capture_output=True, text=True)
        if r.returncode != 0:
            return 'the tree could not be prepared: ' + (r.stderr or r.stdout).strip()[-300:], set()
        r = subprocess.run(['mvn', '-B', '-q', '-o', 'test'], cwd=tree, capture_output=True, text=True,
                           env=dict(os.environ, MAVEN_OPTS='-Xmx1g'), timeout=1800)
        failing = set()
        for f in glob.glob(os.path.join(tree, 'target', 'surefire-reports', 'TEST-*.xml')):
            try:
                for tc in ET.parse(f).getroot().iter('testcase'):
                    if any(c.tag in ('failure', 'error') for c in tc):
                        failing.add(tc.get('classname'))
            except ET.ParseError:
                continue
        if r.returncode != 0 and not failing:
            errors = [l for l in r.stdout.splitlines() if '[ERROR]' in l and '.java' in l]
            return (errors[0] if errors else r.stdout.strip()[-300:]).replace(tree + '/', ''), set()
        return '', failing


if __name__ == '__main__':
    main()
