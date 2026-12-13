#!/usr/bin/env python3
"""Recover an interrupted publication through the packaged app's Continue (T4-MN end-to-end check).

Takes a published project (the Cashbook baseline from kernel_cycle_baseline.py), cuts its journal back to
just after its first publication started -- the publication's files written, nothing after it recorded --
then continues the project in the packaged app against a disposable Neo4j. Checks that startup aborts the
publication, restores the recorded baseline (the created file is gone) and records nothing completed or verified.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

from kernel_project_switch import docker, free_port, journal as normalised, request, visit, wait_for


def events(project):
    return json.loads((project / "meta/kernel/project-events.json").read_bytes())


def cut(path, count):
    """Keeps the first `count` events byte for byte (re-serialising would round the stored decimals)."""
    text = path.read_text()
    decoder = json.JSONDecoder()
    position = text.index("[") + 1
    for _ in range(count):
        while text[position] in " \n\r\t,":
            position += 1
        _, position = decoder.raw_decode(text, position)
    path.write_text(text[:position] + "]")


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("published_project", type=Path)
    args = parser.parse_args()
    jar = args.jar.resolve(strict=True)
    source = args.published_project.resolve(strict=True)
    work = Path(tempfile.mkdtemp(prefix="autobuilder-publication-recovery-"))
    print(work, flush=True)
    projects = work / "projects"
    project = projects / "c"
    shutil.copytree(source, project, ignore=shutil.ignore_patterns("*.log", "*.lock"))

    journal = events(project)
    started = next(i for i, e in enumerate(journal) if e["eventType"] == "IntegrationStarted")
    publication = journal[started]["payload"]["integration"]
    changes = publication["proposal"]["changes"]["changes"]
    created = [c["artifact"]["name"] for c in changes if c["changeType"] == "creation"]
    assert created, "the first publication must create a file for this check"
    for name in created:
        assert (project / "output" / name).is_file(), name  # the interrupted writer got this far
    kept = journal[:started + 1]
    cut(project / "meta/kernel/project-events.json", started + 1)
    kept_normalised = normalised(project)
    before_tail = [e["eventType"] for e in journal[started + 1:started + 4]]

    home, run = free_port(), free_port()
    container = docker("run", "--rm", "-d", "-e", "NEO4J_AUTH=none", "-p", "127.0.0.1::7687", "neo4j:5")
    try:
        bolt = docker("port", container, "7687/tcp").rsplit(":", 1)[1]
        wait_for("Neo4j", lambda: docker("exec", container, "cypher-shell", "-a", "bolt://localhost:7687", "RETURN 1"))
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
                visit(home, run, projects, "c", "CONTINUE_LINEAGE")
            finally:
                app.terminate()
                try:
                    app.wait(timeout=30)
                except subprocess.TimeoutExpired:
                    app.kill()
    finally:
        docker("stop", container)

    # The journal re-serialises its sets in per-JVM order on each append (T5-CB): compare normalised events.
    after = normalised(project)
    assert after[:len(kept)] == kept_normalised, "Continue rewrote journal events"
    tail = [e["eventType"] for e in after[len(kept):]]
    integration_id = publication["proposal"]["id"]["value"]
    assert tail[:2] == ["IntegrationFailed", "IntegrationRecovered"], f"the interrupted start was not rolled back: {tail}"
    assert not any(t in ("IntegrationCompleted", "IntegrationVerified") for t in tail), tail
    for name in created:
        assert not (project / "output" / name).exists(), f"{name} was not rolled back"
    report = {
        "keptThroughRevision": kept[-1]["sequence"],
        "originalNextEvents": before_tail,
        "eventsAppendedByContinue": tail,
        "integration": integration_id,
        "rolledBackCreations": created,
        "publishedInputsAfter": {
            p.relative_to(project / "output").as_posix(): digest(p)
            for p in sorted((project / "output").rglob("*"))
            if p.is_file() and "target" not in p.relative_to(project / "output").parts
        },
    }
    (work / "publication-recovery.json").write_text(json.dumps(report, indent=2) + "\n")
    print(json.dumps(report, indent=2))
    print("Interrupted publication recovered through Continue", flush=True)


if __name__ == "__main__":
    main()
