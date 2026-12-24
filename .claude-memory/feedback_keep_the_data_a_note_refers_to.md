---
name: feedback-keep-the-data-a-note-refers-to
description: Data a note or ticket refers to is copied out of the temporary folder to ~/.autobuilder before the session ends, and the note names the path.
metadata:
  type: feedback
---

2026-12-24, the user: "If results are mentioned in some notes, it's probably worth keeping the data somewhere it can be
referenced permanently."

**Why:** a result whose data is gone can neither be checked nor read again; the session's scratchpad and `/tmp` disappear.

**How to apply:** when a note cites a run, a scratch project or a script's output that `~/.autobuilder/run-archive` does not
hold, copy it with a short README (what it is, build, which notes refer to it), without `target/`, compare the copy with the
original, and write the path into the note. Places: `~/.autobuilder/scratch-projects/<date>_<what>/` for projects run outside
`data/`, `~/.autobuilder/kernel-drivers/<date>_<build>/` for the T4-MA drivers. Field runs through `preflight.sh` are archived by
it. See [[project-log-and-backup-conventions]].
