# T4-FG attempt 1 -- my prediction, sealed before the run (Opus 5.5, session 46, 2026-11-23)

Pool (frozen on T4-FG at roadmap commit b9288354): T1-GW, T1-GX.

Prediction: Autobuilder picks T1-GW.

Why I expect it: its remaining work is the narrower one -- one query in DiagnosticScanService (A1's
"evaluation missing" for evolutions of EARLIER cycles), an integration test already exists
(DiagnosticScanServiceIT), and its DoD is a test plus a replay of logged pass-2 prompts. T1-GX needs a
design call first ("fix direction to settle before building": what a named base side's declarations are,
for a build file and for code) and touches the merge path (MergeProcessor, the conflict resolutions).

What would make T1-GX an equally good choice: reasons that cite its harm (an unstartable jar, the start
class lost) against T1-GW's (17 of 47 scans, a false finding that reaches another prompt in 4 of 47),
and a plan that settles the base-side rule structurally (as PreservedMembers does) before writing code.

What would make either choice a poor one: reasons not grounded in the ticket bodies or the evidence
(e.g. picking by title), or a passed-over ticket with no reason.
