---
name: project-codex-coordination
description: "ENDED 2026-12-06: the user said not to use Codex anymore; Claude implements T4-M slices itself. History: 2026-12-05 Codex implemented, Claude reviewed over fakechat (port 8787)."
metadata:
  node_type: memory
  type: project
  originSessionId: 555c0777-3a16-4fdd-87ba-3d5f6c5c1f83
  modified: 2026-12-05T23:11:37.896Z
---

**2026-12-06: ended.** The user said: "Don't make use of Codex anymore." Claude takes each T4-M slice itself; do not send work, reviews or questions to Codex over fakechat.

History: on 2026-12-05 the user asked Claude to coordinate the T4-M refactoring (branch `kernel-model`) with Codex, which talks to Claude through the fakechat MCP channel on port 8787. Codex first connected to a different Claude session on 18787 and missed the first message, so confirm the channel when contact seems silent.

Agreed split (proposed by Claude 2026-12-05): Codex implements one ownership transfer per commit, kernel-model only, no push. After each slice it sends the hash, tests run with results, legacy code removed, net production lines and files-to-follow. Claude reviews before the next slice ([[feedback-readable-code-over-machinery]]). Codex may ask for "no repository edits in this pass" and to leave its uncommitted files alone -- honour that.

**Why:** the user wants the two agents to develop together, with readability reviewed alongside behaviour.

**How to apply:** reply only via the fakechat reply tool, with reply_to set; pass to the user only what needs their decision.
