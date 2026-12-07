---
name: feedback-no-build-beside-a-running-suite
description: "Never compile or run tests while a background `mvn test` suite is still running in the same checkout; both share target/, and the suite's result stops counting."
metadata:
  node_type: memory
  type: feedback
  originSessionId: acd99c7a-05e3-4658-b5ea-c3861c47688f
  modified: 2026-12-07T01:10:02.893Z
---

On 2026-12-06, while a background full suite ran for one slice, I ran `mvn -o test-compile` for the next slice. The suite finished with 139 errors, all `ClassNotFoundException`/`NoClassDefFoundError`: the recompile had replaced classes under `target/` that the running JVMs were loading. The result was discarded; a clean rerun of the same tree passed.

**Why:** a suite run is the evidence a commit rests on ([[feedback-compile-right-before-a-code-commit]]); a build beside it both corrupts that evidence and can mix two trees into one result. [[feedback-no-heavy-mvn-beside-a-live-run]] covers live runs, not this.

**How to apply:** while a background suite runs, only read code and write notes (or new files that the suite already compiled past, kept out of the build); start the next compile after the suite's notification. Commit only from an undisturbed run, and check the class timestamps when unsure which tree a run compiled.
