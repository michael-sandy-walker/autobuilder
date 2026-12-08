---
name: feedback-switch-off-before-deleting-a-role
description: "Delete the role" does not license removing its signals, engine rules and prompt blocks; prefer switching it off and confirm the cut's extent first (2026-12-07)
metadata:
  type: feedback
---

When the user agrees to "delete" an agent role, do not tear out everything connected to it (signals, engine/eligibility rules, prompt blocks, goal metadata, carried fields). On 2026-12-07 I started removing the analysis role across 35 files; the user stopped it: "No, wait, that's far too invasive to delete the whole analysis role! Also the signals get removed, etc.!" The chosen cut was one line: `autobuilder.analysis.enabled: false` by default, code and signals kept.

**Why:** a role is wired into shared machinery (signal sets, deliberation gates, seeders); removing it changes behaviour far beyond the role, and a switch keeps it reversible.

**How to apply:** before a removal that reaches beyond the role's own package, list what else it touches and offer the least invasive cut (switch off by default) first; build the wider deletion only when the user names that extent. Relates to [[feedback-ship-full-scope]] -- "full scope" is the scope the user agreed to, not every reference.

**2026-12-09, the same role, the other answer:** the user asked "Also, remove the analysis role"; asked for the extent (own code only / everything it touches / leave it off), they chose "Everything it touches" -- signals, context fields, engine and eligibility rules, prompt blocks, goal metadata, all removed. The rule held: the question came first, and the answer, not the request's wording, set the extent. A shared-looking piece can turn out role-only on reading (the analysis injection budget had only the analysis as caller) -- check the callers before calling something shared.
