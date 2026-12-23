#!/usr/bin/env python3
"""Run the fenced Cashbook baseline with scripted candidates and verdicts."""
import argparse
from collections import Counter
from datetime import datetime
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from threading import Thread
import time
from urllib.request import Request, urlopen

from kernel_project_switch import docker, free_port, request, wait_for


REPO = Path(__file__).resolve().parents[1]
ARCHIVE = REPO / "docs/kernel-evidence/2026-12-04"
ENTRY = "src/main/java/org/cashbook/ledger/Entry.java"
LEDGER = "src/main/java/org/cashbook/ledger/Ledger.java"
ENTRY_DIGEST = "b84a645970c48d347946d1692ca7fea93ab872980c0970c1689d3eddd6affcdd"
LEDGER_DIGEST = "38f865bdd60f34d36b871cd0371c9849c58348329280d667b87fba832462be4d"


def scripted_answer(prompt):
    # Whichever check finds that Ledger is missing raises the goal, and each words it its own way.
    package = "Current SubGoal: [BUILD_FIX]" in prompt
    entry = "Current SubGoal: Create Entry" in prompt
    if "There is currently no active subgoal" in prompt and "(none)" in prompt and "#SubGoalAppend" in prompt:
        if not entry and not package:
            return ("PlanRationale: Entry is needed before Ledger.\n#SubGoalAppend\n"
                    "- Create Entry in package org.cashbook.ledger under src/main/java with validation and memo normalization.\n"
                    "Criteria:\n* Entry rejects a null or blank account and a zero amount.\n"
                    "* Entry stores an empty memo when passed null.\nMessage: Start with Entry.")
    if "or one or more #delete directives" in prompt.lower():
        if package:
            source = (ARCHIVE / "package-evidence-required/content" / LEDGER_DIGEST).read_text()
            return f"```java [{LEDGER}]\n{source}\n```"
        if entry:
            source = (ARCHIVE / "fenced-publication/content" / ENTRY_DIGEST).read_text()
            return f"```java [{ENTRY}]\n{source}\n```"
    if "MutationAcceptanceState: ACCEPTED, REJECTED or NOT_EVALUATED" in prompt and (package or entry):
        checks = [f"[{index}] {'✓' if entry else '✗'} {line}"
                  for index, line in re.findall(r"^\[(\d+)\] ✓ or ✗ (.*)$", prompt, re.M)]
        state = "ACCEPTED" if entry else "REJECTED"
        progress = "FULFILLED" if entry else "STAGNATING"
        message = ("Entry now validates and normalizes its arguments." if entry
                   else "Fixture evaluation rejects the proposed packaging fix.")
        return "\n".join([f"Score: {0.95 if entry else 0.20}", f"MutationAcceptanceState: {state}",
                          f"GoalProgressState: {progress}", "CriteriaCheck:", *checks, f"Message: {message}"])
    return None


def read_request(handler):
    if handler.headers.get("Transfer-Encoding", "").lower() != "chunked":
        return handler.rfile.read(int(handler.headers["Content-Length"]))
    chunks = []
    while size := int(handler.rfile.readline().strip(), 16):
        chunks.append(handler.rfile.read(size))
        handler.rfile.readline()
    return b"".join(chunks)


class ModelProxy(BaseHTTPRequestHandler):
    def do_POST(self):
        raw = read_request(self)
        prompt = "\n".join(message["content"] for message in json.loads(raw)["messages"] if message["role"] == "user")
        answer = scripted_answer(prompt)
        if answer is None:
            try:
                request = Request(self.server.upstream, data=raw, headers={"Content-Type": "application/json"})
                with urlopen(request, timeout=180) as reply:
                    payload = reply.read()
            except OSError as error:
                self.send_error(502, str(error))
                return
        else:
            payload = json.dumps({"choices": [{"index": 0, "message": {"role": "assistant", "content": answer},
                                               "finish_reason": "stop"}]}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(payload)


def completed_cycles(project):
    trace = project / "logs/behaviour.ndjson"
    if not trace.exists():
        return None
    events = []
    for record in re.split(r"(?m)(?=^\{)", trace.read_text()):
        if record.strip():
            try:
                events.append(json.loads(record))
            except json.JSONDecodeError:
                return None
    completed = [event for event in events if event["event"] == "cycle_end"]
    return (events, completed[:2]) if len(completed) >= 2 else None


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def inspect(project, events, completed):
    cutoff = datetime.fromisoformat(completed[-1]["timestamp"]).timestamp()
    journal = json.loads((project / "meta/kernel/project-events.json").read_text())
    prefix = [event for event in journal if event["occurredAt"] <= cutoff]
    counts = Counter(event["eventType"] for event in prefix)
    assert counts["MutationAccepted"] == counts["IntegrationVerified"] == 1, counts
    evaluations = [event["payload"] for event in prefix if event["eventType"] == "MutationEvaluationObserved"]
    evaluated = {}
    for evaluation in evaluations:
        for change in evaluation["proposal"]["changeSet"]["changes"]:
            revision = change["candidate"]
            evaluated[change["artifact"]["name"]] = (
                evaluation["proposal"]["id"]["value"], revision["content"]["id"]["value"]["value"])
    entry_id, entry_digest = evaluated[ENTRY]
    ledger_id, ledger_digest = evaluated[LEDGER]
    assert (entry_digest, ledger_digest) == (ENTRY_DIGEST, LEDGER_DIGEST)
    acceptance = next(event["payload"] for event in prefix if event["eventType"] == "MutationAccepted")
    assert acceptance["mutationId"]["value"] == entry_id
    assert [event["payload"]["merged"] for event in completed] == [True, False]
    assert digest(project / "output" / ENTRY) == entry_digest
    assert not (project / "output" / LEDGER).exists()

    # The evaluation's verdict per candidate; the journal's own answer is the MutationAccepted event above.
    verdicts = {}
    for path in (project / "meta/kernel-shadow").glob("coverage-*.json"):
        coverage = json.loads(path.read_text())
        if coverage.get("candidateId"):
            verdicts[coverage["candidateId"]] = coverage["legacyVerdict"]
    assert verdicts[entry_id] == "ACCEPTED"
    assert verdicts[ledger_id] == "REJECTED"

    readback = next(event["payload"]["evidence"]["payload"]["id"]["value"]["value"]
                    for event in prefix if event["eventType"] == "EvidenceRecorded"
                    and event["payload"]["evidence"]["type"]["name"] == "published-tree-readback")
    published = json.loads((project / "meta/kernel/content" / readback).read_text())["inputs"]
    output = project / "output"
    live = {path.relative_to(output).as_posix(): digest(path) for path in output.rglob("*")
            if path.is_file() and "target" not in path.relative_to(output).parts}
    assert published == live, (published, live)

    results = []
    for end in completed:
        cycle = [event for event in events if event.get("cycleId") == end["cycleId"]]
        start = next(event for event in cycle if event["event"] == "cycle_start")
        elapsed = datetime.fromisoformat(end["timestamp"]) - datetime.fromisoformat(start["timestamp"])
        results.append({"cycle": end["cycleId"], "elapsedMs": round(elapsed.total_seconds() * 1000),
                        "roleOrder": [event["payload"]["role"] for event in cycle if event["event"] == "agent_selected"],
                        "stopReason": end["payload"].get("endReason"), **end["payload"]})
    return {"cycles": results, "entryDigest": entry_digest, "ledgerDigest": ledger_digest,
            "entryVerdict": verdicts[entry_id], "ledgerVerdict": verdicts[ledger_id],
            "journalThroughSecondCycle": prefix[-1]["sequence"], "verifiedPublications": 1,
            "publishedInputs": published, "readbackDigest": readback}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("--upstream", default="http://127.0.0.1:11434/v1/chat/completions")
    parser.add_argument("--model", default="qwen3.8")
    args = parser.parse_args()
    jar = args.jar.resolve(strict=True)
    project = Path(tempfile.mkdtemp(prefix="autobuilder-fenced-cycle-"))
    print(project, flush=True)
    shutil.copytree(REPO / "data/cashbook/bootstrap", project / "bootstrap")
    output = project / "output"
    shutil.copytree(project / "bootstrap/spec", output)
    for name in ("pom.xml", "README.md"):
        shutil.copyfile(project / "bootstrap/module" / name, output / name)

    container = docker("run", "--rm", "-d", "-e", "NEO4J_AUTH=none", "-p", "127.0.0.1::7687", "neo4j:5")
    try:
        bolt = docker("port", container, "7687/tcp").rsplit(":", 1)[1]
        wait_for("Neo4j", lambda: docker("exec", container, "cypher-shell",
                                        "-a", "bolt://localhost:7687", "RETURN 1"))
        with ThreadingHTTPServer(("127.0.0.1", 0), ModelProxy) as proxy, (project / "console.log").open("w") as log:
            proxy.upstream = args.upstream
            Thread(target=proxy.serve_forever, daemon=True).start()
            run = free_port()
            env = {**os.environ, "FILE_BASE_PATH": str(project)}
            with subprocess.Popen([
                "java", "-Dautobuilder.home.port=0", "-Dserver.address=127.0.0.1", "-jar", str(jar),
                f"--server.port={run}", "--spring.profiles.active=dev-auto,fast",
                "--autobuilder.start.mode=ADOPT_PROJECT", "--autobuilder.run.budget-minutes=6",
                "--autobuilder.scheduler.inter-cycle-delay-ms=3000",
                "--autobuilder.propose.at-run-end=false",
                "--autobuilder.build.isolate-evaluation-probes=true", "--autobuilder.build.isolate-deferred-probes=true",
                "--autobuilder.build.test-gate.enabled=false",
                f"--llm.api.url=http://127.0.0.1:{proxy.server_port}/v1/chat/completions", f"--llm.api.model={args.model}",
                f"--spring.data.neo4j.uri=bolt://127.0.0.1:{bolt}", "--spring.data.neo4j.password=",
                f"--spring.neo4j.uri=bolt://127.0.0.1:{bolt}", "--spring.neo4j.authentication.password=",
            ], cwd=project, env=env, stdout=log, stderr=subprocess.STDOUT) as app:
                try:
                    wait_for("adopted project waiting for a goal",
                             lambda: request(run, "/autobuilder/start-state")["awaitingGoal"])
                    goal = (project / "bootstrap/seed.txt").read_bytes()
                    req = Request(f"http://127.0.0.1:{run}/autobuilder/goal", data=goal,
                                  headers={"Content-Type": "text/plain"})
                    with urlopen(req, timeout=60) as reply:
                        assert json.load(reply)["ok"]
                    limit = time.monotonic() + 360
                    while time.monotonic() < limit and app.poll() is None:
                        if result := completed_cycles(project):
                            report = inspect(project, *result)
                            (project / "cycle-baseline.json").write_text(json.dumps(report, indent=2) + "\n")
                            print("Fenced Cashbook acceptance and rejection passed", flush=True)
                            return
                        time.sleep(0.5)
                    raise RuntimeError(f"Two cycles did not finish. See {project / 'console.log'}.")
                finally:
                    app.terminate()
                    try:
                        app.wait(timeout=20)
                    except subprocess.TimeoutExpired:
                        app.kill()
            proxy.shutdown()
    finally:
        docker("stop", container)


if __name__ == "__main__":
    main()
