#!/usr/bin/env python3
"""Move top-level classes to another package: package line, every fully qualified reference in src/main and src/test,
and the imports that same-package use made unnecessary. Usage: move_classes.py new.pkg old.pkg.ClassA old.pkg.ClassB ..."""
import os, re, sys, subprocess
BASE = 'com.walpro.autobuilder'
ROOTS = ['src/main/java', 'src/test/java']
new_pkg = sys.argv[1] if sys.argv[1].startswith(BASE) else BASE + '.' + sys.argv[1]
moves = {}
for fq in sys.argv[2:]:
    fq = fq if fq.startswith(BASE) else BASE + '.' + fq
    pkg, name = fq.rsplit('.', 1)
    moves[fq] = (pkg, name)

def path_of(root, pkg, name): return os.path.join(root, *pkg.split('.'), name + '.java')
def java_files():
    for r in ROOTS:
        for d, _, fs in os.walk(r):
            for f in fs:
                if f.endswith('.java'): yield os.path.join(d, f)
def pkg_of(text):
    m = re.search(r'^package\s+([\w.]+)\s*;', text, re.M); return m.group(1) if m else ''
def add_import(text, fq):
    if re.search(r'^import\s+' + re.escape(fq) + r'\s*;', text, re.M): return text
    m = list(re.finditer(r'^import\s+[^;]+;\s*$', text, re.M))
    at = m[-1].end() if m else re.search(r'^package\s+[\w.]+\s*;\s*$', text, re.M).end()
    return text[:at] + '\nimport ' + fq + ';' + text[at:]
def uses(text, name):
    body = re.sub(r'/\*.*?\*/', '', text, flags=re.S)
    body = re.sub(r'//[^\n]*', '', body)
    body = re.sub(r'"(?:\\.|[^"\\])*"', '""', body)
    body = re.sub(r'^(package|import)\s[^;]*;', '', body, flags=re.M)
    return re.search(r'(?<![\w.])' + re.escape(name) + r'\b', body) is not None

# 1. physically move each class (main or test)
moved_paths = {}
for fq, (pkg, name) in moves.items():
    for r in ROOTS:
        src = path_of(r, pkg, name)
        if os.path.exists(src):
            dst = path_of(r, new_pkg, name); os.makedirs(os.path.dirname(dst), exist_ok=True)
            subprocess.run(['git', 'add', src], check=True)
            subprocess.run(['git', 'mv', src, dst], check=True); moved_paths[dst] = pkg
assert len(moved_paths) == len(moves), ('not found', set(moves) - set())
old_pkgs = {pkg for pkg, _ in moves.values()}
moved_names = {name: pkg for pkg, name in moves.values()}
for f in java_files():
    t = open(f, encoding='utf-8').read(); o = t
    # fully qualified references
    for fq, (pkg, name) in moves.items():
        t = re.sub(re.escape(fq) + r'\b', new_pkg + '.' + name, t)
    here = pkg_of(t)
    if f in moved_paths:
        t = re.sub(r'^package\s+[\w.]+\s*;', 'package ' + new_pkg + ';', t, count=1, flags=re.M)
        old = moved_paths[f]
        # siblings left behind in the old package, used without import
        olddir = [path_of(r, old, '') for r in ROOTS]
        for r in (ROOTS if f.startswith('src/test') else ROOTS[:1]):
            d = os.path.join(r, *old.split('.'))
            if not os.path.isdir(d): continue
            for g in os.listdir(d):
                if g.endswith('.java'):
                    n = g[:-5]
                    if n not in moved_names and uses(t, n): t = add_import(t, old + '.' + n)
    elif here in old_pkgs:
        for name, pkg in moved_names.items():
            if pkg == here and uses(t, name): t = add_import(t, new_pkg + '.' + name)
    # wildcard imports of an old package
    for pkg in old_pkgs:
        if re.search(r'^import\s+' + re.escape(pkg) + r'\.\*\s*;', t, re.M):
            for name, p in moved_names.items():
                if p == pkg and uses(t, name): t = add_import(t, new_pkg + '.' + name)
    for pkg in old_pkgs:
        if not any(os.path.isdir(os.path.join(r, *pkg.split('.'))) and any(x.endswith('.java') for x in os.listdir(os.path.join(r, *pkg.split('.')))) for r in ROOTS):
            t = re.sub(r'^import\s+' + re.escape(pkg) + r'\.\*\s*;\s*\n', '', t, flags=re.M)
    # a moved class's own file no longer needs imports of its new siblings
    if pkg_of(t) == new_pkg:
        t = re.sub(r'^import\s+' + re.escape(new_pkg) + r'\.[A-Z]\w*\s*;\s*\n', '', t, flags=re.M)
    if t != o: open(f, 'w', encoding='utf-8').write(t)
print('moved', len(moves), 'to', new_pkg)
