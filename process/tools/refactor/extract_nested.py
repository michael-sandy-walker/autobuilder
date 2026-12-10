#!/usr/bin/env python3
"""Make a nested type top-level in its outer class's package. Usage: extract_nested.py pkg.Outer Nested [NewName]"""
import os, re, sys
BASE = 'com.walpro.autobuilder'; ROOTS = ['src/main/java', 'src/test/java']
outer_fq = sys.argv[1] if sys.argv[1].startswith(BASE) else BASE + '.' + sys.argv[1]
nested = sys.argv[2]; new = sys.argv[3] if len(sys.argv) > 3 else nested
pkg, outer = outer_fq.rsplit('.', 1)
path = os.path.join(ROOTS[0], *pkg.split('.'), outer + '.java')
t = open(path, encoding='utf-8').read()
m = re.search(r'\n([ \t]*)((?:/\*\*(?:(?!\*/).)*\*/\s*)?(?:@[\w.]+(?:\([^)]*\))?\s*)*)(public\s+)?(static\s+)?(record|enum|class|interface)\s+' + nested + r'\b', t, re.S)
assert m, 'nested declaration not found'
start = m.start() + 1
i = t.index('{', m.end()); depth = 0
# a record header may contain braces only in its parameter annotations -- skip to the body brace after ')'
if m.group(5) == 'record':
    depth_p = 0; j = t.index('(', m.end())
    for k in range(j, len(t)):
        if t[k] == '(': depth_p += 1
        elif t[k] == ')':
            depth_p -= 1
            if depth_p == 0: i = t.index('{', k); break
for k in range(i, len(t)):
    if t[k] == '{': depth += 1
    elif t[k] == '}':
        depth -= 1
        if depth == 0: end = k + 1; break
decl = t[start:end]; indent = m.group(1)
decl = '\n'.join(l[len(indent):] if l.startswith(indent) else l for l in decl.split('\n'))
decl = re.sub(r'\b(public\s+)?static\s+(record|enum|class|interface)\s+' + nested + r'\b', r'public \2 ' + new, decl, count=1)
decl = re.sub(r'(?<!public )\b(record|enum|class|interface)\s+' + nested + r'\b', r'public \1 ' + new, decl, count=1) if not re.search(r'public\s+(record|enum|class|interface)\s+' + new + r'\b', decl) else decl
if new != nested: decl = re.sub(r'(?<![\w.])' + nested + r'\b', new, decl)
imports = re.findall(r'^import\s+[^;]+;', t, re.M)
code = re.sub(r'/\*.*?\*/|//[^\n]*', '', decl, flags=re.S)
needed = [im for im in imports if re.search(r'\b' + re.escape(re.sub(r'^import\s+(static\s+)?', '', im)[:-1].rsplit('.', 1)[1]) + r'\b', code) or im.endswith('.*;')]
# sibling nested types of the outer still referenced from the declaration
if re.search(r'(?<![\w.])' + outer + r'\.', code) is None:
    for other in re.findall(r'\b(?:record|enum|class|interface)\s+(\w+)', t):
        if other not in (outer, nested) and re.search(r'(?<![\w.])' + other + r'\b', code):
            decl = re.sub(r'(?<![\w.])' + other + r'\b', outer + '.' + other, decl)
out = 'package ' + pkg + ';\n\n' + ('\n'.join(needed) + '\n\n' if needed else '') + decl.strip() + '\n'
open(os.path.join(ROOTS[0], *pkg.split('.'), new + '.java'), 'w', encoding='utf-8').write(out)
t = t[:start] + t[end:].lstrip('\n')
open(path, 'w', encoding='utf-8').write(t)
nested_fq = outer_fq + '.' + nested; new_fq = pkg + '.' + new
for r in ROOTS:
    for d, _, fs in os.walk(r):
        for f in fs:
            if not f.endswith('.java'): continue
            p = os.path.join(d, f); s = open(p, encoding='utf-8').read(); o = s
            imported_nested = re.search(r'^import\s+' + re.escape(nested_fq) + r'\s*;', s, re.M)
            s = re.sub(r'^import\s+' + re.escape(nested_fq) + r'\s*;', 'import ' + new_fq + ';', s, flags=re.M)
            s = re.sub(re.escape(nested_fq) + r'\b', new_fq, s)
            s = re.sub(r'(?<![\w.])' + outer + r'\.' + nested + r'\b', new, s)
            if imported_nested and new != nested: s = re.sub(r'(?<![\w."])' + nested + r'\b(?!\s*\()', new, s)
            if p == path and new != nested: s = re.sub(r'(?<![\w."])' + nested + r'\b(?!\s*\()', new, s)
            here = re.search(r'^package\s+([\w.]+)', s, re.M)
            if s != o and here and here.group(1) != pkg and re.search(r'(?<![\w.])' + new + r'\b', s) \
                    and not re.search(r'^import\s+' + re.escape(new_fq) + r'\s*;', s, re.M):
                at = list(re.finditer(r'^import\s+[^;]+;\s*$', s, re.M))
                pos = at[-1].end() if at else here.end() + 1
                s = s[:pos] + '\nimport ' + new_fq + ';' + s[pos:]
            if s != o: open(p, 'w', encoding='utf-8').write(s)
print('extracted', nested_fq, '->', new_fq)
