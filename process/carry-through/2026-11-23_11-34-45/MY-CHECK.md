# T4-FG attempt 1 (repeat 2026-11-23_11-34-45) -- my own check for T1-GX, written before reading the patch

Written 2026-11-23 (Opus 5.5, session 46) from T1-GX's DoD as it stood at the pinned commit cc88db76. The patch turned
out to be empty, so it could not have shaped this check.

T1-GX is done when, on the recorded trees (data/gradient-flower-field-2: the 17:49 archive as the base, the held
flower pom as the other side, the 17:52 mutation as the candidate), a merge resolution that names the receiving
project's pom as the base yields a pom that keeps artifactId `app` and its <mainClass>, with the brought dependencies
added -- the candidate refused or repaired; a resolution naming the other side as base keeps that side's instead
(known negative); and the full suite passes. Instrument: a test over those three files (copied in as fixtures), plus
the full suite on the pinned commit with the patch.

Applied to the final tree: no file changed, no test added -> not done. Autobuilder's own outcome (LEFT OPEN) agrees.
