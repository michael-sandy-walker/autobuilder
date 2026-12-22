---
name: feedback-check-before-creating-a-file-by-shell
description: Before creating a file with a shell heredoc (cat > / tee), check the path does not exist; the Write tool refuses an unread file, the shell does not. A suite count lower than expected is a lost test until shown otherwise.
metadata:
  type: feedback
---

2026-12-22: writing a "new" test with `cat > .../CycleContextDataRoundTripTest.java <<EOF` replaced an existing class of that name and its four tests (`a156404c`, restored in `1b398688`). Git showed `M`, not `A`, and the suite came out 4 short of the expected count; I first explained the gap away as a data-dependent parameterised test.

**Why:** the Write tool refuses to overwrite a file that hasn't been read, but a shell redirect overwrites silently. A plausible name for a new test often belongs to an existing one.

**How to apply:** create new files with the Write tool, or `test -e path` first. When `git status` shows `M` for a file you believe is new, stop and look. When the suite count differs from what you expect, find the missing class before giving any other explanation ([[feedback-read-test-results-from-the-run]]).
