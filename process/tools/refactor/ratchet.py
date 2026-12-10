#!/usr/bin/env python3
"""Apply LayerDependencyTest's report (down to N / gone) to its UPWARD list. Usage: ratchet.py <surefire log>"""
import re, sys
log = open(sys.argv[1], encoding='utf-8', errors='replace').read()
p = 'src/test/java/com/walpro/autobuilder/LayerDependencyTest.java'; s = open(p).read()
for a, b, n in set(re.findall(r'([a-z_]+) -> ([a-z_]+): down to (\d+) files', log)):
    s, k = re.subn(r'Map\.entry\("' + a + ' -> ' + b + r'", \d+\)', f'Map.entry("{a} -> {b}", {n})', s); assert k == 1, (a, b)
for a, b in set(re.findall(r'([a-z_]+) -> ([a-z_]+): gone', log)):
    s, k = re.subn(r'\n\s*Map\.entry\("' + a + ' -> ' + b + r'", \d+\),?', '', s); assert k == 1, (a, b)
s = re.sub(r',(\s*\);)', r'\1', s)   # the last entry keeps no trailing comma
new = re.findall(r'new upward edge ([a-z_]+ -> [a-z_]+)', log)
if new: print('NEW UPWARD EDGES (not applied):', sorted(set(new)))
open(p, 'w').write(s); print('entries left:', s.count('Map.entry('))
