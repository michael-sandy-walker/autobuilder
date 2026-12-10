#!/usr/bin/env python3
"""Exercise the packaged home launcher against an isolated Neo4j and scratch projects."""
import argparse
import hashlib
import json
import os
import re
from pathlib import Path
import shutil
import socket
import subprocess
import tempfile
import time
from urllib.error import URLError
from urllib.request import Request, urlopen


def docker(*args):
    return subprocess.check_output(["docker", *args], text=True, stderr=subprocess.PIPE, timeout=60).strip()


def free_port():
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        return listener.getsockname()[1]


def request(port, path, body=None, *, post=False):
    data = json.dumps(body).encode() if post else None
    req = Request(f"http://127.0.0.1:{port}{path}", data, {"Content-Type": "application/json"})
    with urlopen(req, timeout=10) as reply:
        return json.load(reply)


def wait_for(description, check):
    limit = time.monotonic() + 90
    while time.monotonic() < limit:
        try:
            result = check()
            if result:
                return result
        except (URLError, TimeoutError, subprocess.CalledProcessError):
            pass
        time.sleep(0.5)
    raise RuntimeError(f"Timed out waiting for {description}")


def journal(project):
    events = json.loads((project / "meta/kernel/project-events.json").read_bytes())
    # The Java codec serializes these sets in an unspecified order on each append.
    for event in events:
        fulfillment = event["payload"].get("fulfillment")
        if fulfillment:
            for field in ("satisfiedCriteria", "assessmentIds", "completionEvidence"):
                fulfillment[field].sort(key=lambda value: json.dumps(value, sort_keys=True))
        # Two more sets, journaled since the 2026-12-06 baseline (capability grants, verified publications).
        grant = event["payload"].get("grant")
        if grant:
            grant["scope"]["resources"].sort(key=lambda value: json.dumps(value, sort_keys=True))
        verification = event["payload"].get("verification")
        if isinstance(verification, dict) and "verifiedArtifacts" in verification:
            verification["verifiedArtifacts"].sort(key=lambda value: json.dumps(value, sort_keys=True))
    return events


def snapshot(project):
    raw = (project / "meta/kernel/project-events.json").read_bytes()
    events = json.loads(raw)
    from_bootstrap = events[0]["payload"]["projectId"]
    files = sorted((project / "output").rglob("*"))
    return {
        "projectId": from_bootstrap,
        "revision": events[-1]["sequence"],
        "journalSha256": hashlib.sha256(raw).hexdigest(),
        "verifiedPublications": sum(event["eventType"] == "IntegrationVerified" for event in events),
        "sources": {
            path.relative_to(project).as_posix(): hashlib.sha256(path.read_bytes()).hexdigest()
            for path in files if path.is_file() and "target" not in path.relative_to(project / "output").parts
        },
    }


def regrounding_suffix(previous, current):
    assert current[:len(previous)] == previous, "Continue rewrote existing journal events"
    suffix = current[len(previous):]
    assert all(event["eventType"] == "GoalDispositionRecorded"
               and event["payload"]["kind"] == "REGROUNDED"
               and event["payload"]["rationale"] == "Resumed kernel lineage"
               for event in suffix), suffix
    return len(suffix)


def visit(home, run, projects, project, mode):
    request(home, "/home/start", {"project": project, "mode": mode, "profiles": "dev-local"}, post=True)

    def running():
        state = request(home, "/home/state")
        if state["state"] == "FAILED":
            raise RuntimeError(state["failure"])
        return state if state["state"] == "RUNNING" else None

    state = wait_for(project + " run context", running)
    assert Path(state["project"]).resolve() == projects / project, state
    assert state["runPort"] == run, state
    info = request(run, "/autobuilder/start-state")
    assert Path(info["targetPath"]) == projects / project and info["allowed"], info
    result = snapshot(projects / project)
    result["lineageId"] = info["lineageId"]
    assert request(home, "/home/stop", post=True)["state"] in ("RUNNING", "ENDED")
    wait_for(project + " halt", lambda: request(home, "/home/state")["state"] == "ENDED")
    assert request(home, "/home/return", post=True)["state"] == "IDLE"

    def run_closed():
        with socket.socket() as connection:
            connection.settimeout(1)
            return connection.connect_ex(("127.0.0.1", run)) != 0

    wait_for(project + " run port release", run_closed)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("published_project", type=Path)
    args = parser.parse_args()
    jar = args.jar.resolve(strict=True)
    source = args.published_project.resolve(strict=True)
    work = Path(tempfile.mkdtemp(prefix="autobuilder-project-switch-"))
    print(work, flush=True)
    projects = work / "projects"
    shutil.copytree(source, projects / "a", ignore=shutil.ignore_patterns("*.log", "*.lock"))
    (projects / "b/bootstrap").mkdir(parents=True)
    (projects / "b/bootstrap/seed.txt").write_text("Build a project that records an inventory.\n")
    before = snapshot(projects / "a")
    original_events = journal(projects / "a")
    assert before["verifiedPublications"] > 0
    home, run = free_port(), free_port()
    container = docker("run", "--rm", "-d", "-e", "NEO4J_AUTH=none", "-p", "127.0.0.1::7687", "neo4j:5")
    try:
        bolt = docker("port", container, "7687/tcp").rsplit(":", 1)[1]
        wait_for("Neo4j", lambda: docker("exec", container, "cypher-shell",
                                        "-a", "bolt://localhost:7687", "RETURN 1"))
        env = os.environ.copy()
        env.pop("FILE_BASE_PATH", None)
        with (work / "console.log").open("w") as console:
            app = subprocess.Popen([
                "java", f"-Duser.home={work}", f"-Dautobuilder.home.projects-dir={projects}",
                f"-Dautobuilder.home.port={home}", "-Dserver.address=127.0.0.1",
                f"-Dspring.neo4j.uri=bolt://127.0.0.1:{bolt}", "-Dspring.neo4j.authentication.password=",
                f"-Dspring.data.neo4j.uri=bolt://127.0.0.1:{bolt}", "-Dspring.data.neo4j.password=",
                "-jar", str(jar), f"--server.port={run}", "--autobuilder.scheduler.enabled=false",
                "--autobuilder.propose.at-run-end=false", "--autobuilder.obligations.generate=false",
            ], cwd=work, env=env, stdout=console, stderr=subprocess.STDOUT)
            try:
                wait_for("home", lambda: request(home, "/home/state")["state"] == "IDLE")
                first = visit(home, run, projects, "a", "CONTINUE_LINEAGE")
                first_events = journal(projects / "a")
                first_regroundings = regrounding_suffix(original_events, first_events)
                print("A continued and returned home", flush=True)
                second = visit(home, run, projects, "b", "NEW_PROJECT")
                print("B started and returned home", flush=True)
                assert snapshot(projects / "a")["journalSha256"] == first["journalSha256"]
                third = visit(home, run, projects, "a", "CONTINUE_LINEAGE")
                second_regroundings = regrounding_suffix(first_events, journal(projects / "a"))
                assert first["lineageId"] == third["lineageId"]
                assert first["projectId"] == third["projectId"]
                assert snapshot(projects / "b")["journalSha256"] == second["journalSha256"]
                assert before["sources"] == third["sources"]
                assert before["verifiedPublications"] == third["verifiedPublications"]
                assert first["lineageId"] != second["lineageId"]
                assert first["projectId"] != second["projectId"]
                assert second["verifiedPublications"] == 0
                # Bring a legacy tree through startup with its lineage and graph intact and its journal absent.
                legacy = projects / "b"
                legacy_file = legacy / "output/Legacy.txt"
                legacy_file.write_text("Legacy publication fixture.\n")
                (legacy / "meta/kernel").rename(work / "b-initial-kernel")
                imported = visit(home, run, projects, "b", "CONTINUE_LINEAGE")
                assert imported["lineageId"] == second["lineageId"]
                assert imported["projectId"] == second["projectId"]
                assert imported["sources"]["output/Legacy.txt"] == hashlib.sha256(legacy_file.read_bytes()).hexdigest()
                imported_events = journal(legacy)
                import_event = next(event for event in imported_events if event["eventType"] == "LegacyStateImported")
                artifact_digest = import_event["payload"]["baseline"]["Legacy.txt"]["content"]["id"]["value"]["value"]
                assert imported["sources"]["output/Legacy.txt"] == artifact_digest
                state = request(home, "/home/graph/unattributed")
                assert state["ok"], state
                logs = (work / "console.log").read_text()
                runs = re.findall(r"inherited lineageId=" + re.escape(first["lineageId"]) + r" \(runId=([^)]*)\)", logs)
                assert len(set(runs)) == 2, runs
                report = {"initialA": before, "firstA": first, "firstB": second, "secondA": third,
                          "aRunIds": runs, "aResumeRegroundings": [first_regroundings, second_regroundings],
                          "legacyImport": imported,
                          "graphUnattributed": state["byLabel"], "runPortReleasedAfterEachVisit": True}
                (work / "project-switch.json").write_text(json.dumps(report, indent=2) + "\n")
                print("A → B → A and legacy import passed", flush=True)
            finally:
                app.terminate()
                try:
                    app.wait(timeout=20)
                except subprocess.TimeoutExpired:
                    app.kill()
                    app.wait(timeout=10)
    finally:
        docker("stop", container)


if __name__ == "__main__":
    main()
