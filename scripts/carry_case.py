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

usage: carry_case.py <selection.json> <name> [--max-closure N]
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
           f"    on which tree: {check.get('tree') or '-'}", '',
           '  Write the tests the change needs yourself, beside the existing ones. The existing tests must keep',
           '  passing: they are the operator\'s, and if one of them fails, the code is what is wrong.',
           '  Keep the project\'s packages, classes and naming.', '',
           '  OBJECTIVE: the change the ticket asks for, shown by tests you add, with the whole suite passing.']
    return '\n'.join(out) + '\n'


def main():
    a = argparse.ArgumentParser()
    a.add_argument('selection'); a.add_argument('name')
    a.add_argument('--max-closure', type=int, default=400)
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
    allowed, _, existing = lc.cut_around(before, core, closure, lambda ext: True, ())
    # A test the selection named is kept only when the cut's own rule keeps it: attempt 2026-11-23_03-28-40 named an
    # IT that boots the whole application; the rule left it out, this line added it back without its helper class,
    # and the module's tests did not compile for the whole run.
    for t in tests_named:
        if t not in existing:
            print(f'named by the selection but left out of the cut: {t}', file=sys.stderr)
    b = os.path.join(ROOT, 'data', o.name, 'bootstrap')
    if os.path.exists(b):
        refuse(f'{b} exists; a toy case is versioned, never overwritten')
    os.makedirs(os.path.join(b, 'module'))
    open(os.path.join(b, 'origin-rev'), 'w').write(rev + '\n')
    open(os.path.join(b, 'module', 'files.txt'), 'w').write(
        f"# The cut for {tid} (T4-FG carry-through, attempt {sel.get('attempt')}): main sources around the files the\n"
        f"# selection named and their existing tests, read from git at origin-rev. Generated by scripts/carry_case.py.\n"
        + '\n'.join(allowed + existing) + '\n')
    open(os.path.join(b, 'module', 'pom.xml'), 'w').write(lc.module_pom(rev, o.name))
    open(os.path.join(b, 'module', 'README.md'), 'w').write(
        f"# {o.name}\n\nA part of Autobuilder, cut out at {rev[:10]} for {tid}: "
        + ', '.join(sorted(p.rsplit('/', 1)[1][:-5] for p in allowed)) + '.\n')
    open(os.path.join(b, 'seed.txt'), 'w').write(seed(sel, ticket, core))
    open(os.path.join(b, 'protected-paths.txt'), 'w').write(
        '# T4-CQ: paths under output/ the loop may not write, one glob per line.\n'
        '# The existing tests are the operator\'s; the loop may ADD tests.\n' + '\n'.join(existing) + '\n')
    open(os.path.join(b, 'yardstick'), 'w').write(
        '# T4-DG: the yardstick this target is scored by. One line: <script> [mode]\n'
        'scripts/smoke_carry_case.sh terminating\n')
    open(os.path.join(b, 'carry.json'), 'w').write(json.dumps(
        {'ticket': tid, 'attempt': sel.get('attempt'), 'decision': sel.get('decision'), 'pinned': rev,
         'rule': sel.get('rule')}, indent=2) + '\n')
    open(os.path.join(b, 'VERSION'), 'w').write('1\n')
    open(os.path.join(b, 'CHANGELOG.md'), 'w').write(
        f"# {o.name}\n\n## v1 -- {datetime.date.today().isoformat()}\n\n- reason: generated by scripts/carry_case.py for "
        f"{tid} (decision {sel.get('decision')}) at {rev[:10]}: {len(core)} named class(es), {len(allowed)} main files, "
        f"{len(existing)} existing tests.\n"
        f"- bootstrap digest: `{toycase_version.digest(o.name)}`\n")
    problem = compiles(o.name)
    if problem:
        shutil.rmtree(os.path.join(ROOT, 'data', o.name))   # the cut this call just wrote, never an older one
        refuse(f"the cut's own tests do not compile, so a run could not judge any change: {problem}")
    print(f"CARRY-CUT: {o.name}: {tid} at {rev[:8]}, {len(core)} named, {len(allowed)} main files, "
          f"{len(existing)} existing tests -> {b}")


def compiles(name):
    """The cut prepared once and its main and test sources compiled, before any run is spent on it. Empty when they
    compile; otherwise the first compiler error."""
    with tempfile.TemporaryDirectory() as tmp:
        tree = os.path.join(tmp, 'tree')
        r = subprocess.run([os.path.join(ROOT, 'scripts', 'prepare_module_change.sh'), name, tree],
                           capture_output=True, text=True)
        if r.returncode != 0:
            return 'the tree could not be prepared: ' + (r.stderr or r.stdout).strip()[-300:]
        r = subprocess.run(['mvn', '-B', '-q', '-o', 'test-compile'], cwd=tree, capture_output=True, text=True,
                           env=dict(os.environ, MAVEN_OPTS='-Xmx1g'), timeout=900)
        if r.returncode == 0:
            return ''
        errors = [l for l in r.stdout.splitlines() if '[ERROR]' in l and '.java' in l]
        return (errors[0] if errors else r.stdout.strip()[-300:]).replace(tree + '/', '')


if __name__ == '__main__':
    main()
