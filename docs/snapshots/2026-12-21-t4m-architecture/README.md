# T4-M architecture before and after -- snapshot of 2026-12-21

Drawn 2026-12-21 at `11caa148` (branch `kernel-model`, after T4-MD closed), published as
https://claude.ai/artifact/5CpswJWqve4bs97edWTsx9. Open `index.html` in a browser; it is self-contained except for
its web fonts.

What it shows:

- **Before:** the state at the architecture review of 2026-12-15 -- `AutobuilderService` and `GoalPlannerService`
  in the middle of everything, every role on the shared cycle context.
- **After:** what the designs in `docs/architecture/` describe once T4-MC, T4-MW, T4-ME, T4-MF, T4-MG, T4-MK,
  T4-ML and T4-MM are done.
- **Detail:** entry points, the run layer, one cycle in ten steps with where each step's work happens today, and the
  data each step reads and writes, grouped by authority.
- **Where the work goes:** every job of the two classes with its new owner and status, and the tickets.

This is a snapshot, not a design: its status columns age with each step (T4-MC step 1 was done the same day, at
`568ad409`). Where it and `docs/architecture/T4-M*.md` or the tickets in `.claude-memory/roadmap.md` differ, those
win. The five jobs it found no design placing are carried in [T4-MC's open decisions](../../architecture/T4-MC.md).
