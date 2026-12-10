#!/usr/bin/env python3
"""Rewrite markdown links to .java files that moved: a link whose target no longer exists is pointed at the one file of
that name in src/ (left alone when none or several). Usage: fix_doc_links.py doc.md ..."""
import os, re, sys
REPO = os.getcwd()
names = {}
for r in ('src/main/java', 'src/test/java'):
    for d, _, fs in os.walk(r):
        for f in fs:
            if f.endswith('.java'): names.setdefault(f, []).append(os.path.join(d, f))
link = re.compile(r'\]\(([^)\s]*?(src/(?:main|test)/java/[^)\s]*?/([A-Za-z0-9_]+\.java)))(#[^)]*)?\)')
for doc in sys.argv[1:]:
    t = open(doc, encoding='utf-8').read(); n = 0
    def fix(m):
        global n
        full, repo_rel, name, anchor = m.group(1), m.group(2), m.group(3), m.group(4) or ''
        if os.path.exists(os.path.join(REPO, repo_rel)): return m.group(0)
        hits = names.get(name, [])
        if len(hits) != 1: return m.group(0)
        n += 1
        return '](' + full[:len(full) - len(repo_rel)] + hits[0] + anchor + ')'
    t2 = link.sub(fix, t)
    if t2 != t: open(doc, 'w', encoding='utf-8').write(t2); print(doc, n, 'links')
