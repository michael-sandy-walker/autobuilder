---
name: project-architecture-review-authoritative
description: 2026-12-15 the user made ChatGPT's kernel-model architecture review authoritative; T4-M tickets reopened, T4-MR..MU filed; ownership transfer is the measure, not ticket DoDs.
metadata:
  type: project
---

On 2026-12-15 the user pasted ChatGPT's architecture review of branch `kernel-model` and said: "take that evaluation as authoritative as it gets. We were indeed 'working through a list of tickets' one by one instead of seeing the bigger picture."

Done the same day: T4-MC, MD, ME, MF, MK, ML, MM, MN, MO reopened (each with an appended added-work/added-DoD entry); T4-MQ released and widened; T4-MP gated behind Milestone A; new T4-MR (reconciliation + authority audit, start here), T4-MS (Milestone A gate), T4-MT (adapter register), T4-MU (journal scalability). Full review text: `docs/kernel-model-architecture-review-2026-12-15.md`.

**Why:** closed tickets gave a misleading picture of architectural completion; the measure is whether ownership and decision-making moved, not whether a ticket's own DoD passed.

**How to apply:**
- Where the review conflicts with an earlier decision, the review wins for T4-M work: the 2026-12-10 "Maven modules not adopted" is overturned (T4-MN); T4-MD slice 26's "extract only if it holds state or I/O" check no longer blocks planner decomposition (ownership transfer is the test). [[feedback-readable-code-over-machinery]] still governs HOW code is written, not WHETHER the review's ownership splits happen.
- Before closing any reopened T4-M ticket, check its added DoD against T4-MR's reconciliation row.
- Order (2026-12-15, `docs/architecture/README.md`): T4-MN first (build-enforced modules, so later moves are checked), then the review's priorities (T4-MD/MC/ML, T4-MG/ME/MF, T4-MM, T4-MK, T4-MQ, T4-MO), T4-MS, T4-MP; T4-MT and T4-MU any time. Supersedes the T4-M order in [[project-refactoring-before-north-star]].
- Process rule M-J (user, relaying ChatGPT, 2026-12-15): every such ticket has `docs/architecture/<ticket>.md` (design, migration steps, dependencies, acceptance tests, open decisions); no code before the user has seen its open decisions.
- Q1 decided 2026-12-15: Autobuilder's direct roadmap writes stay governed by the after-the-fact review, outside the kernel.
