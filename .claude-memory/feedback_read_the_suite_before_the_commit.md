---
name: feedback-read-the-suite-before-the-commit
description: "Never queue a commit or a field run behind a suite in the same batch of calls; read the suite's result first. Parallel Maven parts need useIncrementalCompilation=false or they delete each other's test classes."
metadata:
  type: feedback
---

A commit and a field launch go out only after the suite's result has been read, never in the same batch of tool calls as the suite.

**Why:** 2026-12-23, T2-FX (`a1d224b9`): the suite reported 143 failures, and the commit and the field run queued behind it went ahead. The failures were not the code's: the four parallel Maven parts each decided to recompile and wiped the test classes under one another (`NoClassDefFound` on classes that exist). Nobody could know that before looking.

**How to apply:** suite, read, then commit. Parts running side by side: compile once, then `mvn -o test -Dmaven.main.skip=true -Dmaven.resources.skip=true -Dmaven.compiler.useIncrementalCompilation=false -Dtest=...`; four parts, not six (timing tests fail); compare the total with the expected count. Related: [[feedback-compile-right-before-a-code-commit]], [[feedback-no-build-beside-a-running-suite]].
