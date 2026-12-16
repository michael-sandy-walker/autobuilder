---
name: project-stale-test-classes-across-modules
description: after changing a type's signature in one Maven module, mvn test can run stale test classes of another module; clear autobuilder-*/target/test-classes first
metadata:
  type: project
---

Since T4-MN's five modules, incremental compilation does not recompile a module's tests when a type they use changes in another module. Seen 2026-12-15 (T4-MD step 1): `SymbolGroundingServiceTest` still held a `GoalEntity` cast against a record that now returned `GoalView`; it compiled stale and failed at run time with a ClassCastException. Also, `mvn compile -pl <module>` without `-am` resolves sibling modules from `~/.m2` (old jars).

**Why:** a stale class makes a suite result describe a tree that does not exist.
**How to apply:** after a cross-module signature change, `rm -rf autobuilder-*/target/test-classes autobuilder-*/target/classes` before the suite; use `-am` with `-pl`. Related: [[feedback-read-test-results-from-the-run]].
