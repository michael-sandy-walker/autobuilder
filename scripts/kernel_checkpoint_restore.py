#!/usr/bin/env python3
"""Restore checkpoints through the project journal in the packaged app (T4-KO end-to-end check).

Takes a project a run of this build left (its checkpoints name a journal revision) and a second project of
another lineage, copies both to a scratch directory and runs the packaged app against a disposable Neo4j:

1. an operator rewind to an earlier merged point: the files become the ones the journal published at the
   point's revision, through a new verified publication; earlier journal events are unchanged; each goal's
   status is the one it had at the point, a goal created since is retired as rewound out, a goal fulfilled
   then is open (decided 2026-12-14); the planner's GoalStack says the same; no restore mark is left;
2. a checkpoint of the other project, placed beside this one's, is refused and changes nothing;
3. a restore interrupted after its publication started (journal cut after that event by its stored bytes,
   the restore mark left as the service writes it) is rolled back at startup and finished at the next tick.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
from urllib.error import HTTPError
from urllib.request import Request, urlopen

from kernel_project_switch import docker, free_port, journal as normalised, request, wait_for
from kernel_publication_recovery import cut

RESTORE_MARK = "meta/restore-in-progress.json"


def events(project):
    return json.loads((project / "meta/kernel/project-events.json").read_bytes())


def post(port, path):
    """POSTs with no body; returns (status, reply) for a refusal too."""
    try:
        with urlopen(Request(f"http://127.0.0.1:{port}{path}", b"", {"Content-Type": "application/json"}),
                     timeout=120) as reply:
            body = reply.read().decode()
            return reply.status, (json.loads(body) if body.startswith("{") else body)
    except HTTPError as refused:
        return refused.code, json.loads(refused.read().decode())


def published_at(journal, revision):
    """path -> content digest of the files the journal had published at `revision` (replayed here, not by the app)."""
    started, names, files = {}, {}, {}
    for event in journal:
        if event["sequence"] > revision:
            break
        payload = event["payload"]
        if event["eventType"] == "LegacyStateImported":
            for artifact_id, published in payload.get("baseline", {}).items():
                files[artifact_id] = published["content"]["id"]["value"]["value"]
        if event["eventType"] == "IntegrationStarted":
            proposal = payload["integration"]["proposal"]
            started[proposal["id"]["value"]] = proposal["changes"]["changes"]
        if event["eventType"] == "IntegrationCompleted":
            for change in started[payload["proof"]["receipt"]["integrationId"]["value"]]:
                kind = change["changeType"]
                if kind == "creation":
                    artifact = change["artifact"]["id"]["value"]
                    names[artifact] = change["artifact"]["name"]
                    files[artifact] = change["candidate"]["content"]["id"]["value"]["value"]
                elif kind == "modification":
                    files[change["candidate"]["reference"]["id"]["value"]] = change["candidate"]["content"]["id"]["value"]["value"]
                else:
                    files.pop(change["base"]["id"]["value"], None)
    return {names.get(artifact, artifact): digest for artifact, digest in files.items()}


def goal_statuses(journal, revision=None):
    """The planner's id -> kernel status, as the journal had them at `revision` (all of it when None)."""
    sources, status = {}, {}
    for event in journal:
        if revision is not None and event["sequence"] > revision:
            break
        payload, kind = event["payload"], event["eventType"]
        if kind == "ProjectBootstrapped":
            root = payload["rootGoal"]["id"]["value"]
            sources[root] = payload["legacyRootGoalId"]
            status[root] = "ACTIVE"
        elif kind == "LegacyStateImported":
            for goal in payload.get("goals", []):
                status[goal["id"]["value"]] = goal["status"]
            for source, goal in payload.get("goalSources", {}).items():
                sources[goal["value"] if isinstance(goal, dict) else goal] = source
        elif kind == "GoalDefinitionChanged":
            goal = payload["goal"]
            sources[goal["id"]["value"]] = payload["sourceReference"]
            status.setdefault(goal["id"]["value"], goal["status"])
        elif kind == "GoalActivated":
            status[payload["goalId"]["value"]] = "ACTIVE"
        elif kind == "GoalFailed":
            status[payload["goalId"]["value"]] = "FAILED"
        elif kind == "GoalSubsumed":
            status[payload["goalId"]["value"]] = "SUBSUMED"
        elif kind == "GoalFulfilled":
            status[payload["fulfillment"]["goalId"]["value"]] = "FULFILLED"
    return {sources[goal]: value for goal, value in status.items() if goal in sources}


def output_digests(project):
    output = project / "output"
    return {p.relative_to(output).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest()
            for p in sorted(output.rglob("*"))
            if p.is_file() and not {"target", "logs"} & set(p.relative_to(output).parts)}


def planner_statuses(project):
    """The planner's id -> status, from GoalStack.json's goal tree."""
    found = {}

    def walk(node):
        if isinstance(node, dict):
            if isinstance(node.get("id"), str) and isinstance(node.get("status"), str):
                found[node["id"]] = node["status"]
            for value in node.values():
                walk(value)
        elif isinstance(node, list):
            for value in node:
                walk(value)

    walk(json.loads((project / "meta/GoalStack.json").read_text())["goalTree"])
    return found


def graph_goals(container):
    """id -> {status, rewoundOutInCycle} of every Goal node in the disposable Neo4j."""
    rows = docker("exec", container, "cypher-shell", "-a", "bolt://localhost:7687", "--format", "plain",
                  "MATCH (g:Goal) RETURN g.id, g.status, g.rewoundOutInCycle").splitlines()[1:]
    goals = {}
    for row in rows:
        goal, status, out = [None if v.strip() == "NULL" else v.strip().strip('"') for v in row.split(", ")]
        goals[goal] = {"status": status, "rewoundOutInCycle": out}
    return goals


def checkpoint(project, cycle):
    return json.loads((project / "checkpoints" / cycle / "checkpoint.json").read_text())


def expected_goal_statuses(then, now):
    """T4-KO's rule (GoalLifecycleCommands.restoring) applied to the two maps."""
    expected = {}
    for goal, current in now.items():
        before = then.get(goal)
        if before is None:
            expected[goal] = "SUBSUMED"
        elif before in ("CREATED", "ACTIVE", "SUSPENDED", "FULFILLED"):
            expected[goal] = current if current in ("CREATED", "ACTIVE", "SUSPENDED") or current == before else "ACTIVE"
        else:
            expected[goal] = before if before != "CANCELLED" else "SUBSUMED"
    return expected


def start_app(work, projects, jar, bolt, home, run, console, properties=()):
    """`properties`: extra JVM system properties, `name=value`, seen by the home and the run context alike."""
    env = os.environ.copy()
    env.pop("FILE_BASE_PATH", None)
    return subprocess.Popen([
        "java", *[f"-D{p}" for p in properties], f"-Duser.home={work}", f"-Dautobuilder.home.projects-dir={projects}",
        f"-Dautobuilder.home.port={home}", "-Dserver.address=127.0.0.1",
        f"-Dspring.neo4j.uri=bolt://127.0.0.1:{bolt}", "-Dspring.neo4j.authentication.password=",
        f"-Dspring.data.neo4j.uri=bolt://127.0.0.1:{bolt}", "-Dspring.data.neo4j.password=",
        "-jar", str(jar), f"--server.port={run}", "--autobuilder.scheduler.enabled=false",
        "--autobuilder.propose.at-run-end=false", "--autobuilder.obligations.generate=false",
    ], cwd=work, env=env, stdout=console, stderr=subprocess.STDOUT)


def open_project(home, project):
    request(home, "/home/start", {"project": project, "mode": "CONTINUE_LINEAGE", "profiles": "dev-local"}, post=True)

    def running():
        state = request(home, "/home/state")
        if state["state"] == "FAILED":
            raise RuntimeError(state["failure"])
        return state if state["state"] == "RUNNING" else None

    wait_for(project + " run context", running)


def stop(app):
    app.terminate()
    try:
        app.wait(timeout=30)
    except subprocess.TimeoutExpired:
        app.kill()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("project", type=Path, help="a project a run of this build left")
    parser.add_argument("foreign_project", type=Path, help="a project of another lineage with a checkpoint")
    args = parser.parse_args()
    jar = args.jar.resolve(strict=True)
    work = Path(tempfile.mkdtemp(prefix="autobuilder-checkpoint-restore-"))
    print(work, flush=True)
    projects = work / "projects"
    project = projects / "r"
    shutil.copytree(args.project.resolve(strict=True), project, ignore=shutil.ignore_patterns("*.log", "*.lock"))

    original = events(project)
    live_revision = original[-1]["sequence"]
    points = sorted((checkpoint(project, d.name) for d in (project / "checkpoints").iterdir()
                     if (d / "checkpoint.json").exists()), key=lambda c: c["cycleId"])
    bound = [c for c in points if c.get("journalRevision") is not None]
    assert bound, "no checkpoint names a journal revision: the project must come from a run of this build"
    now_files = output_digests(project)
    targets = [c for c in bound if c["merged"] and published_at(original, c["journalRevision"]) != now_files]
    assert targets, "no merged point whose files differ from the live tree"
    target = targets[len(targets) // 2]
    revision = target["journalRevision"]
    expected_files = published_at(original, revision)
    then_goals, now_goals = goal_statuses(original, revision), goal_statuses(original)
    expected_goals = expected_goal_statuses(then_goals, now_goals)

    # A point of another lineage, put beside this project's own as a copied directory would put it.
    foreign_source = args.foreign_project.resolve(strict=True)
    foreign = sorted(d.name for d in (foreign_source / "checkpoints").iterdir() if (d / "checkpoint.json").exists())[-1]
    shutil.copytree(foreign_source / "checkpoints" / foreign, project / "checkpoints" / foreign)
    foreign_record = checkpoint(project, foreign)
    if (foreign_source / foreign_record["snapshotPath"]).exists():
        shutil.copytree(foreign_source / foreign_record["snapshotPath"], project / foreign_record["snapshotPath"])
    assert foreign_record["lineageId"] != target["lineageId"]

    report = {"liveRevision": live_revision, "point": target["cycleId"], "pointRevision": revision,
              "filesChangedByRestore": sorted(k for k in set(now_files) | set(expected_files)
                                              if now_files.get(k) != expected_files.get(k)),
              "goalsAtPoint": then_goals, "goalsBefore": now_goals}
    home, run = free_port(), free_port()
    container = docker("run", "--rm", "-d", "-e", "NEO4J_AUTH=none", "-p", "127.0.0.1::7687", "neo4j:5")
    try:
        bolt = docker("port", container, "7687/tcp").rsplit(":", 1)[1]
        wait_for("Neo4j", lambda: docker("exec", container, "cypher-shell", "-a", "bolt://localhost:7687", "RETURN 1"))
        with (work / "console.log").open("w") as console:
            # 1. The operator's rewind, and 2. the other project's point.
            app = start_app(work, projects, jar, bolt, home, run, console)
            try:
                wait_for("home", lambda: request(home, "/home/state")["state"] == "IDLE")
                open_project(home, "r")
                before_rewind = events(project)
                before_normalised = normalised(project)
                listed = [p["cycleId"] for p in request(run, "/autobuilder/checkpoints")["checkpoints"]]
                assert target["cycleId"] in listed and foreign not in listed, listed
                status, reply = post(run, f"/autobuilder/rewind?toCycle={target['cycleId']}")
                assert status == 200 and reply["ok"], reply
                assert not [f for f in reply["failures"] if "goal[" in f], "rewound-out goals read as divergences"
                report["rewindReply"] = reply
                after_rewind = events(project)
                status, refused = post(run, f"/autobuilder/rewind?toCycle={foreign}")
                assert status == 400 and "another project" in refused["refusedBecause"], refused
                report["foreignRefusal"] = refused["refusedBecause"]
                assert events(project) == after_rewind, "the refused point changed the journal"
            finally:
                stop(app)

            assert normalised(project)[:len(before_rewind)] == before_normalised, "the rewind rewrote journal events"
            restored_files = output_digests(project)
            assert restored_files == expected_files, (restored_files, expected_files)
            appended = after_rewind[len(before_rewind):]
            kinds = [e["eventType"] for e in appended]
            assert kinds.count("IntegrationVerified") == 1 and "IntegrationStarted" in kinds, kinds
            restore_started = len(before_rewind) + kinds.index("IntegrationStarted")
            goals_after = goal_statuses(after_rewind)
            assert goals_after == expected_goals, (goals_after, expected_goals)
            rewound_out = [g for g in now_goals if g not in then_goals]
            planner = planner_statuses(project)
            as_planner = {"ACTIVE": "ACTIVE", "FULFILLED": "COMPLETED", "FAILED": "GIVEN_UP", "SUBSUMED": "SUBSUMED"}
            disagree = {g: (s, planner.get(g)) for g, s in goals_after.items() if as_planner.get(s) != planner.get(g)}
            assert not disagree, f"planner and journal disagree: {disagree}"
            report.update({"eventsAppendedByRewind": kinds, "goalsAfter": goals_after, "rewoundOut": rewound_out,
                           "plannerAfter": planner})
            assert not (project / RESTORE_MARK).exists()

            # The goal projection in Neo4j says what the planner says, for every goal the graph holds.
            graph = graph_goals(container)
            in_graph = {g: v for g, v in graph.items() if g in planner}
            stale = {g: (v["status"], planner[g]) for g, v in in_graph.items() if v["status"] != planner[g]}
            assert not stale, f"the graph's goal statuses differ from the planner's: {stale}"
            assert all(g in graph for g in rewound_out), "a rewound-out goal is missing from the graph"
            report["graphGoals"] = {"held": len(in_graph), "ofPlanner": len(planner),
                                    "rewoundOutTombstoned": sum(1 for g in rewound_out if graph[g]["rewoundOutInCycle"]),
                                    "rewoundOut": len(rewound_out)}

            # 3. Interrupted: the journal cut right after the restore's publication started, the mark left behind.
            cut(project / "meta/kernel/project-events.json", restore_started + 1)
            (project / RESTORE_MARK).write_text(json.dumps(
                {"toCycleId": target["cycleId"], "mode": "FAITHFUL", "trigger": "operator"}))
            kept = normalised(project)
            app = start_app(work, projects, jar, bolt, home, run, console)
            try:
                wait_for("home", lambda: request(home, "/home/state")["state"] == "IDLE")
                open_project(home, "r")
                status, reply = post(run, "/autobuilder/evolve")
                report["tickAfterRestart"] = reply
            finally:
                stop(app)
            resumed = normalised(project)
            assert resumed[:len(kept)] == kept, "the restart rewrote journal events"
            tail = [e["eventType"] for e in resumed[len(kept):]]
            assert tail[:2] == ["IntegrationFailed", "IntegrationRecovered"], tail
            assert tail.count("IntegrationVerified") == 1, tail
            assert output_digests(project) == expected_files
            # The tick finishes the restore and then runs a cycle, which may rightly close a goal: the restore is judged by
            # the journal as it left it, before the cycle's first attempt.
            after = events(project)
            finished = len(kept) + tail.index("IntegrationVerified")
            cycle = next((n for n in range(finished, len(after)) if after[n]["eventType"] == "ExecutionRequested"), len(after))
            assert goal_statuses(after[:cycle]) == expected_goals
            assert not (project / RESTORE_MARK).exists()
            report["eventsAppendedByRestartAndTick"] = tail
    finally:
        docker("stop", container)
    (work / "checkpoint-restore.json").write_text(json.dumps(report, indent=2) + "\n")
    print(json.dumps(report, indent=2))
    print("Checkpoint restore through the journal passed", flush=True)


if __name__ == "__main__":
    main()
