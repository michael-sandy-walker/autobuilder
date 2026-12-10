#!/usr/bin/env python3
"""Read javac's 'cannot find symbol ... class X' errors from a maven log and import the one class X in the tree."""
import os, re, sys
log = open(sys.argv[1], encoding='utf-8', errors='replace').read()
names = {}
for r in ('src/main/java', 'src/test/java'):
    for d, _, fs in os.walk(r):
        for f in fs:
            if f.endswith('.java'):
                names.setdefault(f[:-5], set()).add(os.path.relpath(os.path.join(d, f), r)[:-5].replace('/', '.'))
fixes = {}
for m in re.finditer(r'ERROR\S*\s+(/\S+\.java):\[\d+,\d+\] cannot find symbol\s*\n\S*\s*symbol:\s+(?:class|variable) (\w+)', log):
    fixes.setdefault(m.group(1), set()).add(m.group(2))
for m in re.finditer(r'ERROR\S*\s+(/\S+\.java):\[\d+,\d+\] package ([A-Z]\w*) does not exist', log):
    fixes.setdefault(m.group(1), set()).add(m.group(2))
done = 0
for path, syms in fixes.items():
    t = open(path, encoding='utf-8').read()
    for s in syms:
        cands = [c for c in names.get(s, ()) if c.startswith('com.walpro')]
        main = [c for c in cands if os.path.exists('src/main/java/' + c.replace('.', '/') + '.java')]
        pick = main if len(main) == 1 else cands
        if len(pick) != 1 or re.search(r'^import\s+' + re.escape(pick[0]) + ';', t, re.M): continue
        at = list(re.finditer(r'^import\s+[^;]+;\s*$', t, re.M))
        pos = at[-1].end() if at else re.search(r'^package[^;]+;', t, re.M).end()
        t = t[:pos] + '\nimport ' + pick[0] + ';' + t[pos:]; done += 1
    open(path, 'w', encoding='utf-8').write(t)
print('imports added:', done)
