#!/usr/bin/env python3
"""T4-MO slice 4 in the packaged app: the reasoning provider is proposed and certified on a project's recorded tasks.

Copies a project a run of this build left (its tasks recorded, with the built-in's evaluations) and runs the packaged
app against it and a disposable Neo4j, with the local model the configuration names:
- the listing shows the application's own provider `autobuilder:evolution-reasoning` with the whole project as its
  scope, not registered;
- proposing it registers it as the operator's candidate, pinned to its class bytes, the class named in its
  provenance; proposing it again is refused;
- the certifier replays the newest recorded tasks on it (the evolution call at reasoning effort medium) and decides;
  the report, the time it took and every answer the model cut short or ran away with are kept;
- nothing is promoted: that is the operator's;
- restarted with the provider switched off, it is not in the application: not listed, a proposal is refused.

Usage: kernel_reasoning_provider.py <app jar> <project> [--tasks N]
"""
import argparse
import json
from pathlib import Path
import re
import shutil
import tempfile
import time

from kernel_project_switch import docker, free_port, request, wait_for
from kernel_checkpoint_restore import open_project, post, start_app, stop

NAME = "autobuilder:evolution-reasoning"


def installed_row(run):
    rows = [row for row in request(run, "/autobuilder/capabilities")["installed"]
            if row["capability"].startswith(NAME + "@")]
    return rows[0] if rows else None


def certify(run, capability, tasks):
    status, started = post(run, f"/autobuilder/capabilities/certifications?capability={capability}&tasks={tasks}")
    assert status == 202, started
    began = time.monotonic()
    deadline = began + 4 * 3600
    while request(run, "/autobuilder/capabilities")["certification"]["running"]:
        assert time.monotonic() < deadline, "the certification did not end"
        time.sleep(10)
    return request(run, "/autobuilder/capabilities")["certification"]["last"], round(time.monotonic() - began)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("project", type=Path, help="a project with recorded tasks")
    parser.add_argument("--tasks", type=int, default=5)
    parser.add_argument("--effort", default=None,
                        help="the provider's effort instead of the configured one; 'none' replays the built-in's own"
                             " call through the certifier -- the baseline the replay itself sets")
    args = parser.parse_args()
    app_jar = args.jar.resolve(strict=True)
    work = Path(tempfile.mkdtemp(prefix="autobuilder-reasoning-provider-"))
    print(work, flush=True)
    projects = work / "projects"
    project = projects / "p"
    shutil.copytree(args.project.resolve(strict=True), project, ignore=shutil.ignore_patterns("*.log", "*.lock"))
    # The copy keeps its lineage (the journal is bound to it); the graph is a disposable Neo4j of its own.
    report = {"effort": args.effort or "configured", "recordedTasks": len(list((project / "meta/capability-tasks").glob("*.json")))}

    home, run = free_port(), free_port()
    container = docker("run", "--rm", "-d", "-e", "NEO4J_AUTH=none", "-p", "127.0.0.1::7687", "neo4j:5")
    try:
        bolt = docker("port", container, "7687/tcp").rsplit(":", 1)[1]
        wait_for("Neo4j", lambda: docker("exec", container, "cypher-shell", "-a", "bolt://localhost:7687", "RETURN 1"))
        console_path = work / "console.log"
        with console_path.open("w") as console:
            effort = ([f"autobuilder.kernel.capability-execution.reasoning-evolution.effort={args.effort}"]
                      if args.effort else [])
            app = start_app(work, projects, app_jar, bolt, home, run, console, effort)
            try:
                wait_for("home", lambda: request(home, "/home/state")["state"] == "IDLE")
                open_project(home, "p")
                row = installed_row(run)
                assert row is not None and row["writes"] == "the whole project", row
                capability = row["capability"]
                report["installed"] = row
                registered = {r["capability"] for r in request(run, "/autobuilder/capabilities")["registered"]}
                assert capability not in registered, "not installed by itself"

                status, proposed = post(run, f"/autobuilder/capabilities/proposals/installed?capability={NAME}"
                                             "&proposedBy=operator")
                assert status == 200 and proposed["ok"], proposed
                report["proposal"] = proposed
                status, again = post(run, f"/autobuilder/capabilities/proposals/installed?capability={NAME}"
                                          "&proposedBy=operator")
                assert status == 400 and "already registered" in again["refusedBecause"], again
                row = {r["capability"]: r for r in request(run, "/autobuilder/capabilities")["registered"]}[capability]
                assert row["status"] == "REGISTERED", row
                assert row["provenance"]["installedClass"].endswith(".ReasoningEvolution"), row
                assert row["implementationDigest"] == proposed["implementationDigest"], row

                mark = console_path.stat().st_size
                certification, seconds = certify(run, capability, args.tasks)
                console.flush()
                with console_path.open() as log:
                    log.seek(mark)
                    bounded = [line.strip() for line in log
                               if re.search(r"LLM answer (was cut clean|RAN AWAY|FILLED THE CONTEXT)", line)]
                report["certification"] = {k: certification[k] for k in
                                           ("certified", "reason", "compiled", "builtInCompiled", "accepted",
                                            "builtInAccepted")}
                report["certification"]["seconds"] = seconds
                report["certification"]["tasks"] = [
                    {k: t[k] for k in ("cycle", "answer", "build", "verdict", "builtInBuild", "builtInEvaluatorVerdict",
                                       "evaluatorMessage")} for t in certification["tasks"]]
                report["certification"]["answersBounded"] = bounded
                status = {r["capability"]: r for r in request(run, "/autobuilder/capabilities")["registered"]}[capability]
                report["statusAfter"] = status["status"]
                assert status["status"] in ("REGISTERED", "CERTIFIED"), status
            finally:
                stop(app)

            app = start_app(work, projects, app_jar, bolt, home, run, console,
                            ["autobuilder.kernel.capability-execution.reasoning-evolution.enabled=false"])
            try:
                wait_for("home", lambda: request(home, "/home/state")["state"] == "IDLE")
                open_project(home, "p")
                assert installed_row(run) is None, "switched off, it is not in the application"
                status, off = post(run, f"/autobuilder/capabilities/proposals/installed?capability={NAME}"
                                        "&proposedBy=operator")
                assert status == 400 and "switched off" in off["message"], off
                report["switchedOff"] = off["message"]
            finally:
                stop(app)
    finally:
        docker("stop", container)
    (work / "reasoning-provider.json").write_text(json.dumps(report, indent=2) + "\n")
    print(json.dumps(report, indent=2))
    print("Reasoning provider in the packaged app: done", flush=True)


if __name__ == "__main__":
    main()
