---
name: feedback-plain-moves-need-no-review-round
description: A small capability is moved behind its contract without a draft and decision round; ask the user only when something changes behaviour. Say what exists already apart from what would change.
metadata:
  type: feedback
---

2026-12-24, on the criteria grounding draft: "I get the feeling, that we're repeating... We also implemented something to
let added criteria not block closure, then removed that... and now we're adding it back again?" Nothing was being added
back: the draft described the existing rule (since `524d7268`, 2026-07-07) beside the proposed changes without telling them
apart. What had been removed was another rule (T4-MN step 6, [[feedback-decide-requiredness-before-the-outcome]]).

**Why:** a contract draft with six decisions for one short prompt costs the user more than the move, and mixing "is so
today" with "would change" reads as a proposal to redo old work.

**How to apply:** for the remaining small capabilities of T4-ME step 3 (accepted by the user, "Yes, please"): contract,
built-in, comparison of prompts, host, suite, field run, without a review round. Come back only with what changes
behaviour, each stated as "today ... / would become ...", with the commit where today's rule came from.
