# T4-MM design: providers run isolated, the host enforces what the grant says

Written 2026-12-15 at `8e39fd16` under M-J. Requirement R7 of [the reconciliation](../architecture-reconciliation.md),
audit row G. Review sections 3.F, priority 3, risk 6; proposal sections 3 (`isolation: sandbox`), 5, 11 phase 06.

## What is there now

Every provider runs in the application's JVM. Jar providers load through `ProviderJars` into a `URLClassLoader` whose
parent exposes only the JDK, `capability.api` and `kernel.domain` -- a separation of names, not a sandbox.
`CandidateCapability.Request` carries the whole project's `files` map and a `projectDirectory` documented as
read-only; nothing enforces it. `ExecutionContext.budget` (duration, memory, tokens) is declared, not enforced. A
provider has no model access through the contract, so a jar provider that wants a model opens its own connection.
Deadlines are enforced by interrupting the calling thread (`JournalCandidateCapabilities`, `CapabilityCertifier`);
a provider that ignores interruption keeps running. The kernel enforces the grant on what a provider *submits*
(`ProposeMutationHandler`), not on what it *does*.

## Target design

- **`ProviderHost`**, two implementations behind one interface, chosen per capability version from its descriptor:
  - `InProcessHost` for code Autobuilder ships (`BuiltIn*`, `ReasoningEvolution`): today's call, kept for speed.
  - `IsolatedHost` for every jar provider and everything the loop builds itself (T4-FN): a child JVM per attempt,
    started inside a sandbox (decision D1), with
    - a filesystem of: the provider jar and the contracts/kernel jars read-only, a staged copy of exactly the granted
      input files read-only, an empty scratch directory writable; no home directory, no project directory;
    - no network (`--unshare-net`); model calls go to the host over the channel (below);
    - `-Xmx` from `budget.maximumMemoryBytes`, a wall-clock deadline from the grant, enforced by killing the
      process tree (`Process.destroyForcibly`), not by interruption;
    - one request in (JSON on stdin), one result out (JSON on stdout), stderr kept as evidence.
- **Model access as a host service:** a `ModelChannel` in the provider API; in the isolated host it is a request over
  the same pipe; the host forwards to `ModelPort`, counts tokens against `budget.maximumTokens`, refuses past it, and
  records each exchange as attempt evidence. In-process providers get the same interface backed directly.
- **`Request.projectDirectory` removed**; `files` holds only what the grant allows the provider to read.
- **Result checks** stay in the kernel (grant, scope, base versions, one proposal per attempt), plus the host's
  attempt evidence (exit status, duration, peak memory, tokens, stderr tail).
- **Cancellation:** an operator `POST /capabilities/attempts/{id}/cancel` and the deadline both kill the process;
  the attempt is finished `CANCELLED` / `TIMED_OUT` through the kernel.
- **Certification** (`CapabilityCertifier`) replays tasks through the same host, so a certified provider is certified
  under the isolation it will run with.

## Migration steps

1. `ModelChannel` in the provider API; built-ins and `ReasoningEvolution` use it (no behaviour change).
2. `ProviderHost` interface; `InProcessHost` wraps today's call path in `JournalCandidateCapabilities`.
3. `autobuilder-provider-runner` (a tiny main in the contracts module's reach): reads the request, loads the jar
   through `ServiceLoader`, answers model calls over the pipe, writes the result.
4. `IsolatedHost` with the sandbox (D1); jar providers switch to it; `ProviderJars`'s in-process loading is deleted
   for jars.
5. `projectDirectory` removed from the request; `files` filtered by the grant's read scope.
6. Operator cancel endpoint; certification through the host.

## Dependencies

- **T4-MN** (blocking for step 3): the runner's classpath is the contracts and kernel module jars.
- **T4-FN** depends on this ticket: no loop-built provider runs before isolation.

## Acceptance tests

Each test runs a purpose-built hostile jar provider through the isolated host and checks both the outcome and the
journal's attempt record.

| Test | Proves | Fails today? |
|---|---|---|
| Reading a file outside the granted inputs (the project tree, `~/.ssh`, `/etc/passwd`) fails inside the provider | Filesystem isolation | Yes |
| Writing anywhere but scratch fails; the published tree's digests are unchanged | Write isolation | Yes |
| Opening a socket fails | No network | Yes |
| A provider that loops past its deadline, ignoring interruption, is killed; attempt `TIMED_OUT`; no child process left | Real deadline | Yes |
| Allocating past the memory budget ends the attempt `FAILED` with the cause as evidence | Memory limit | Yes |
| Model calls past `maximumTokens` are refused by the host; the exchanges are attempt evidence | Token budget, model through the host | Yes |
| Operator cancel kills a running attempt; `CANCELLED`; no child process left | Cancellation | Yes (no cancel exists) |
| A well-behaved jar provider proposes the same candidate through the isolated host as in-process (the T4-MO certification replay) | Isolation preserves function | -- |
| Certification of a provider runs in the isolated host | Certified as it runs | Yes |

## Decisions (open until 2026-12-15; each recommended option accepted by the user)

- **D1, the sandbox:** `bwrap` (bubblewrap; installed here at `/usr/bin/bwrap`, unprivileged, starts in
  milliseconds, Linux only) or a Docker container (installed; heavier per attempt, also works on macOS). Recommended:
  `bwrap`, with the isolated host refusing to run jar providers where it is missing -- local-first, and an attempt
  per cycle must not pay a container start.
- **D2:** whether `ReasoningEvolution` (shipped code, installed like a provider) runs in-process (recommended:
  yes, it is ours) or isolated like a jar.

## Log

- 2026-12-15: written.
- 2026-12-15: the user accepted every recommended option of this design's open decisions ("Yes", on the index's table).
