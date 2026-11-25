---
name: feedback-plain-words-for-the-operator
description: Text the operator reads to decide (Observatory titles, review recommendations, prompts whose answers they read) names things by what they do, not by internal labels like A1, T2-EQ, "the cut", #NoDiff
metadata:
  type: feedback
---

Text the operator reads to make a decision is written for someone who has not read the tickets or the code: name a
thing by what it does ("the check that reports a missing evaluation", "my tool that prepares the copy of the code"),
not by its internal label ("A1", "T2-EQ", "the cut", "#NoDiff"). A ticket id may appear, with a few words on what that
ticket is about.

**Why:** the user, 2026-11-23, reviewing in the Observatory: "I don't understand topics like 'carry-through
2026-11-23_03-28-40: the outcome (T4-FG)'. The topic description is very vague and within the 'Why' things like 'A1',
'A0', etc. didn't make sense for me, either." My recommendations were full of such labels, and so was Autobuilder's
selection reason, because its prompt said "ground every reason in the tickets' own text" and it copied their labels.

**How to apply:** before writing a recommendation, a record title or a prompt whose answer reaches the operator,
read it as the user would and replace every label with what it means. Same family as
[[feedback-no-internal-ids-in-model-facing-text]] (that one is about prompts the model reads) and
[[feedback-neutral-vocabulary]].

**2026-11-25, decision ids too:** the user: "Id's like T1-GX#14 are very relative. Only in a specific window, #NR is
that NR if you know what I mean." A decision id (`T1-GX#14` = Autobuilder's 14th recorded decision on T1-GX; a run
draft's `2026-11-25_13-15-52#4`) is stable but says nothing without a lookup, and it reads like the walkthrough's
positional #1..#n. To the operator, name a decision by what it did plus its reference in the user's chosen format
(same day): "Could you write it, e.g., like T1-GX#3, 2026-09-25-12-49-01? Then everybody can pick his favourite
identifiable part" -- e.g. "the run evidence Autobuilder added to T1-GX (T1-GX#14, 2026-11-25_12-49-58)", local time,
to the second, an underscore between date and time like the run stamps ("To make things consistent: use an underscore
between the date and time"). The Observatory writes it the same way.
