#!/usr/bin/env python3
"""What followed each analysis execution, over the run archive: the fate of the subgoals it injected
(against the other subgoals of the same runs) and whether evolution later touched the files its findings named
(against whether evolution was already touching them before)."""
import gzip, json, os, re, sys, collections
from datetime import datetime

ARCH = os.path.expanduser('~/.autobuilder/run-archive')
TS = re.compile(r'^(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3})')
INJ = re.compile(r'AnalysisAgent (?:stored \d+ acceptance criteria for subgoal|injected subgoal) \[(goal-[0-9a-f-]+)\]')
EXEC = 'Executing agent (role=analysis)'
CUR = re.compile(r'(?:Current SubGoal: .*\(Id: |currentSubGoalId=)(goal-[0-9a-f-]{36})')

def ts(s):
    return datetime.strptime(s, '%Y-%m-%d %H:%M:%S.%f')

WANT = ('"subgoal_promoted"', '"mutation_merged"', '"goal_status_changed"', '"mutation_proposed"')

def events(path):
    """Streams the concatenated pretty JSON: one object per top-level brace block; only the wanted kinds are parsed."""
    buf = []; depth = 0; instr = False; esc = False
    with gzip.open(path, 'rt', errors='replace') as fh:
        for line in fh:
            if depth == 0 and not buf and not line.strip(): continue
            buf.append(line)
            for ch in line:
                if instr:
                    if esc: esc = False
                    elif ch == '\\': esc = True
                    elif ch == '"': instr = False
                elif ch == '"': instr = True
                elif ch == '{': depth += 1
                elif ch == '}': depth -= 1
            if depth == 0 and buf:
                block = ''.join(buf); buf = []
                if len(block) < 200000 and any(w in block[:400] for w in WANT):
                    try: yield json.loads(block)
                    except ValueError: pass
            elif len(buf) > 20000:
                buf = []; depth = 0; instr = False

def bts(o):
    t = o.get('timestamp', '')[:23].replace('T', ' ')
    return ts(t) if len(t) == 23 else None

tot = collections.Counter()
inj_fate = collections.Counter(); other_fate = collections.Counter()
inj_merges = []; other_merges = []
inj_reasons = collections.Counter()
paths_named = paths_after = paths_before = paths_after_only = 0
runs_with_analysis = 0

for run in sorted(os.listdir(ARCH)):
    d = os.path.join(ARCH, run)
    log, beh = os.path.join(d, 'autobuilder.log.gz'), os.path.join(d, 'behaviour.ndjson.gz')
    if not (os.path.exists(log) and os.path.exists(beh)): continue
    tot['runs'] += 1
    execs = []; injected = {}; responses = []; current_obs = []
    last = None; collecting = None; block = []
    with gzip.open(log, 'rt', errors='replace') as fh:
        for line in fh:
            m = TS.match(line)
            if collecting is not None:
                if m or len(block) > 200:
                    b = ''.join(block)
                    if 'Findings:' in b and 'ProposedExecutableSubGoals:' in b:
                        responses.append((collecting, b))
                    collecting = None; block = []
                else:
                    block.append(line); continue
            if m: last = ts(m.group(1))
            mc = CUR.search(line)
            if mc and last and (not current_obs or current_obs[-1][1] != mc.group(1)): current_obs.append((last, mc.group(1)))
            if EXEC in line: execs.append(last)
            m2 = INJ.search(line)
            if m2: injected[m2.group(1)] = last
            if '[LLM RESPONSE]' in line and execs and last and (last - execs[-1]).total_seconds() < 1200:
                collecting = last; block = []
    if not execs: continue
    runs_with_analysis += 1
    tot['analysis_execs'] += len(execs)
    # behaviour: current subgoal spans, merges, statuses, proposals
    promoted = []; merges = []; status = {}; reasons = {}; proposals = []
    for o in events(beh):
        e = o.get('event'); p = o.get('payload') or {}; t = bts(o)
        if e == 'subgoal_promoted' and p.get('toId'): promoted.append((t, p['toId']))
        elif e == 'mutation_merged': merges.append(t)
        elif e == 'goal_status_changed' and p.get('goalId'):
            status[p['goalId']] = p.get('to'); reasons[p['goalId']] = p.get('reason') or ''
        elif e == 'mutation_proposed': proposals.append((t, set(p.get('files') or [])))
    spans = []
    for k, (t, gid) in enumerate(current_obs):
        end = current_obs[k + 1][0] if k + 1 < len(current_obs) else None
        spans.append((gid, t, end))
    current_ids = {g for g, _, _ in spans}
    for gid in current_ids | set(injected):
        n = 0; was_current = False
        for g, t0, t1 in spans:
            if g != gid or t0 is None: continue
            was_current = True
            n += sum(1 for m in merges if m and m >= t0 and (t1 is None or m < t1))
        fate = status.get(gid, 'no status change')
        key = fate + ('' if was_current else ' (never current)')
        if gid in injected:
            inj_fate[key] += 1; inj_merges.append(n if was_current else None)
            if fate == 'COMPLETED': inj_reasons[re.sub(r'\(score=[0-9.]+\)', '', reasons[gid])[:60]] += 1
        else:
            other_fate[key] += 1; other_merges.append(n)
    # findings paths: touched by the next 3 proposals vs the 3 before
    for t, b in responses:
        sect = b.split('Findings:', 1)[1].split('Hypotheses:', 1)[0]
        for line in sect.split('\n'):
            parts = [x.strip() for x in line.split('::')]
            if len(parts) < 3: continue
            path = parts[2].strip('` ')
            if not path or path == '(n/a)' or '/' not in path: continue
            paths_named += 1
            after = [f for tt, f in proposals if tt and tt > t][:3]
            before = [f for tt, f in proposals if tt and tt < t][-3:]
            hit = lambda fs: any(any(x == path or x.endswith('/' + path) or path.endswith(x) for x in f) for f in fs)
            a, bb = hit(after), hit(before)
            paths_after += a; paths_before += bb; paths_after_only += (a and not bb)

def merges_summary(xs):
    xs = [x for x in xs if x is not None]
    return f"{len(xs)} current, {sum(1 for x in xs if x > 0)} with >=1 merge while current"

print(f"runs scanned {tot['runs']}, with analysis {runs_with_analysis}, analysis executions {tot['analysis_execs']}")
print(f"injected by analysis: {sum(inj_fate.values())}  {dict(inj_fate.most_common())}")
print(f"  {merges_summary(inj_merges)}")
print(f"  completed how: {dict(inj_reasons.most_common(8))}")
print(f"other subgoals that became current (same runs): {sum(other_fate.values())}  {dict(other_fate.most_common(6))}")
print(f"  {merges_summary(other_merges)}")
print(f"findings naming a file: {paths_named}; touched by the next 3 proposals {paths_after}; by the 3 before {paths_before}; after but not before {paths_after_only}")
