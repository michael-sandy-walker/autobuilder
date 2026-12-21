---
name: feedback-no-history-notes-in-code
description: "In code and test data, say what a thing is or does, not where it came from: no '(was X's)', 'moved from', 'step N took this' notes -- git holds the history (the user, 2026-12-21: 'That's noise'). Imports vs full names: the pragmatic one per situation."
metadata:
  type: feedback
---

When code moves between classes, the entries, comments and messages at the new place describe what it is or does now.
A note on where it used to live -- `"bootstrap/seed.txt (T4-MC step 3: was AutobuilderService's)"` in
`PublishedTreeWritersTest`, `// T4-MC step 3: the start-of-run pass is the project lifecycle's.` -- is noise.

**Why:** the user, 2026-12-21, on that list entry: "Why do you also write ... within PublishedTreeWritersTest? That's
noise." The move is in the commit and the ticket entry; the code is read for what holds now.

**How to apply:** after moving code, update owner lists, contract tests and comments to the new owner with the same
wording they had, nothing added. A ticket tag in front of a description (`/** T4-MC: what this does */`) is the
codebase's convention and stays; a sentence about the move does not. Where the move matters for a later step (a
temporary seam, a changed order), it goes in the design doc or ticket, not the code. Related:
[[feedback-readable-code-over-machinery]], [[feedback-plain-words-for-the-operator]].

**Imports or fully qualified names (the user, 2026-12-21, after asking why I wrote most package names out: "Use the
more pragmatic one, depending on the situation"):** imports in a new class and wherever a name repeats (a test helper
called 80 times); a full name for a one-off in a file that already spells its collaborators out, or where a short name
would clash. Scripted edits are no reason for full names -- add the import.
