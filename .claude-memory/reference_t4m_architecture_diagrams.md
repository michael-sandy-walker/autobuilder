---
name: reference-t4m-architecture-diagrams
description: "Pointer to the before/after T4-M architecture diagrams (docs/snapshots/2026-12-21-t4m-architecture/, also a claude.ai artifact): AutobuilderService and GoalPlannerService before, one owner per job after, one cycle end to end. A snapshot; the designs in docs/architecture/ win."
metadata:
  type: reference
---

`docs/snapshots/2026-12-21-t4m-architecture/` (`index.html`, `README.md`); also published as
https://claude.ai/artifact/5CpswJWqve4bs97edWTsx9. Drawn 2026-12-21 at `11caa148` for the user (session that
asked "what's next" after T4-MD closed). Three diagrams: before (the 2026-12-15 review's state), after (all T4-M
designs done), detail (entry points, run layer, one cycle in ten steps with where each step's work happens today,
data by authority), plus a list of every job of the two deleted classes and its new owner.

Use it when the user asks for the big picture of T4-M. It is a SNAPSHOT: its "to do" rows age with each step
(T4-MC step 1 was done the same day, `568ad409`). The source of truth stays `docs/architecture/T4-M*.md` and the
tickets in `roadmap.md`; where the page differs, they win. Its five unplaced jobs went into the T4-MC design's
open decisions ([[project-architecture-review-authoritative]]).

The user keeps a markdown/PDF export outside the repo; not referenced here, because memory travels with the
repository and that folder does not -- the repo copy under `docs/snapshots/` is the one to open (the user's choice,
2026-12-21).
