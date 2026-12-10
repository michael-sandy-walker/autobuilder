#!/usr/bin/env python3
"""Transitive project classes a class needs (imports, qualified names, same-package simple names); code only."""
import os, re, sys
from collections import deque
root = 'src/main/java'; BASE = 'com.walpro.autobuilder'
cls = {}
for d, _, fs in os.walk(os.path.join(root, *BASE.split('.'))):
    for f in fs:
        if f.endswith('.java'):
            p = os.path.join(d, f); fq = os.path.relpath(p, root)[:-5].replace('/', '.'); cls[fq] = p
bypkg = {}
for fq in cls: bypkg.setdefault(fq.rsplit('.', 1)[0], set()).add(fq.rsplit('.', 1)[1])
def code(t):
    t = re.sub(r'/\*.*?\*/', '', t, flags=re.S); t = re.sub(r'//[^\n]*', '', t); return re.sub(r'"(?:\\.|[^"\\])*"', '""', t)
def deps(fq):
    t = code(open(cls[fq], encoding='utf-8').read()); pkg = fq.rsplit('.', 1)[0]; out = set()
    for m in re.findall(re.escape(BASE) + r'(?:\.[a-z_]+)+\.[A-Z]\w*', t):
        while m not in cls and m.count('.') > 2 and m.rsplit('.', 1)[1][0].isupper():
            m = m.rsplit('.', 1)[0]
        if m in cls: out.add(m)
    body = re.sub(r'^(package|import)\s[^;]*;', '', t, flags=re.M)
    for n in bypkg.get(pkg, ()):
        if n != fq.rsplit('.', 1)[1] and re.search(r'(?<![\w.])' + n + r'\b', body): out.add(pkg + '.' + n)
    return out
stop = tuple(BASE + '.' + s for s in sys.argv[2].split(',')) if len(sys.argv) > 2 else ()
start = BASE + '.' + sys.argv[1]; seen = {start}; q = deque([start]); edges = {}
while q:
    c = q.popleft(); edges[c] = deps(c)
    for d in edges[c]:
        if d not in seen and not d.startswith(stop): seen.add(d); q.append(d)
short = lambda x: x[len(BASE) + 1:]
print(len(seen), 'classes')
for c in sorted(seen): print(f'{short(c):70} {sum(1 for _ in open(cls[c]))} lines')
