---
name: project-architecture-review-authoritative
description: 2026-12-15 the user made ChatGPT's kernel-model architecture review authoritative; T4-M tickets reopened, T4-MR..MU filed; ownership transfer is the measure, not ticket DoDs.
metadata:
  type: project
---

On 2026-12-15 the user pasted ChatGPT's architecture review of branch `kernel-model` and said: "take that evaluation as authoritative as it gets. We were indeed 'working through a list of tickets' one by one instead of seeing the bigger picture."

Done the same day: T4-MC, MD, ME, MF, MK, ML, MM, MN, MO reopened (each with an appended added-work/added-DoD entry); T4-MQ released and widened; T4-MP gated behind Milestone A; new T4-MR (reconciliation + authority audit, start here), T4-MS (Milestone A gate), T4-MT (adapter register), T4-MU (journal scalability). The full review text is not in the repo; its points are carried into the ticket entries.

**Why:** closed tickets gave a misleading picture of architectural completion; the measure is whether ownership and decision-making moved, not whether a ticket's own DoD passed.

**How to apply:**
- Where the review conflicts with an earlier decision, the review wins for T4-M work: the 2026-12-10 "Maven modules not adopted" is overturned (T4-MN); T4-MD slice 26's "extract only if it holds state or I/O" check no longer blocks planner decomposition (ownership transfer is the test). [[feedback-readable-code-over-machinery]] still governs HOW code is written, not WHETHER the review's ownership splits happen.
- Before closing any reopened T4-M ticket, check its added DoD against T4-MR's reconciliation row.
- Order: T4-MR, then the review's priorities (application ownership, modules, isolation, knowledge, second artifact type, self-development), T4-MS, T4-MP. Supersedes the T4-M order in [[project-refactoring-before-north-star]].
