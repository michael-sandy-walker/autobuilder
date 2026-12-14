#!/usr/bin/env python3
"""Propose and certify candidate provider jars in the packaged app (T4-MO slices 1 and 2).

Builds a small evolution provider against the capability contract inside the packaged jar, puts it in the
capabilities folder of a scratch home, copies a project, and runs the packaged app against a disposable Neo4j:
the folder lists the jar; proposing it registers the provider in the project journal as the proposer's candidate,
pinned to the jar's digest, with its provenance; proposing it again and proposing a jar in the host's own namespace
are refused; registered is not selectable; after a restart the jar is loaded again at startup.

With a project a run of this build left (its tasks recorded), slice 2: the certifier replays the recorded tasks on
three providers -- one that answers "unusable", one that writes pom.xml back unchanged (an answer that changes
nothing does not count), and one that appends a comment to pom.xml (changes something and compiles, then goes to
the loop's evaluator -- the bar since 2026-12-14 is its verdict against its recorded verdicts on the built-in's
answers). All three are refused; none is promoted.

Slice 3, the operator's endpoints: promoting an uncertified version and withdrawing one that is not active are
refused in plain words; revoking it is done and final -- a rollback to it is then refused.
"""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile

from kernel_project_switch import docker, free_port, request, wait_for
from kernel_checkpoint_restore import open_project, post, start_app, stop

PROVIDER = """
package fixture;
import com.walpro.autobuilder.capability.api.*;
import com.walpro.autobuilder.kernel.domain.QualifiedName;
import com.walpro.autobuilder.kernel.domain.capability.*;
import java.util.*;
public class {cls} implements CandidateCapability {{
    public CapabilityDescriptor descriptor() {{
        return new CapabilityDescriptor(new CapabilityReference(new CapabilityId(new QualifiedName("{ns}", "{name}")),
                new CapabilityVersion("1")), "{name} from a jar", Set.of(new CapabilityType("autobuilder", "evolution", 1)),
                Set.of(), Set.of(CONTRACT), Set.of(CandidateWrite.ARTIFACT_WRITE));
    }}
    public CapabilityResult<Answer> execute(Request input, ExecutionContext context) {{
        {body}
    }}
}}
"""


UNUSABLE = 'return new CapabilityResult.Success<>(new Unusable("a fixture", null), List.of(), Map.of());'
ECHO = ('return new CapabilityResult.Success<>(new Changes(List.of(new Write("pom.xml", input.files().get("pom.xml"))), '
        'List.of(), "pom.xml as it is", null), List.of(), Map.of());')
COMMENT = ('return new CapabilityResult.Success<>(new Changes(List.of(new Write("pom.xml", input.files().get("pom.xml")'
           '.replace("</project>", "<!-- certified -->\\n</project>"))), List.of(), "a comment", null), List.of(), Map.of());')


def provider_jar(app_jar, work, folder, jar_name, cls, namespace, name, revision, body=UNUSABLE):
    """Compiles the provider against the app's own classes and packs it with its service file."""
    contract = work / "contract"
    if not contract.exists():
        with zipfile.ZipFile(app_jar) as packaged:
            for entry in packaged.namelist():
                if entry.startswith("BOOT-INF/classes/") and not entry.endswith("/"):
                    target = contract / entry[len("BOOT-INF/classes/"):]
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_bytes(packaged.read(entry))
    source = work / "src" / cls / "fixture" / f"{cls}.java"
    source.parent.mkdir(parents=True, exist_ok=True)
    source.write_text(PROVIDER.format(cls=cls, ns=namespace, name=name, body=body))
    classes = work / "classes" / cls
    subprocess.check_call(["javac", "-cp", str(contract), "-d", str(classes), str(source)])
    folder.mkdir(parents=True, exist_ok=True)
    jar = folder / jar_name
    manifest = "Manifest-Version: 1.0\n" + (f"Autobuilder-Source-Revision: {revision}\n" if revision else "")
    with zipfile.ZipFile(jar, "w") as out:
        out.writestr("META-INF/MANIFEST.MF", manifest)
        for path in sorted(classes.rglob("*.class")):
            out.write(path, path.relative_to(classes).as_posix())
        out.writestr("META-INF/services/com.walpro.autobuilder.capability.api.CandidateCapability", f"fixture.{cls}\n")
    return jar


def certify(run):
    """Slice 2: unusable, unchanged and comment-only answers are all refused -- the last by the loop's evaluator."""
    import time
    results = {}
    for jar in ("echo.jar", "comment.jar"):
        status, proposed = post(run, f"/autobuilder/capabilities/proposals?jar={jar}&proposedBy=operator")
        assert status == 200, proposed
    for capability in ("fixture:ledger-writer@1", "fixture:echo@1", "fixture:comment@1"):
        status, started = post(run, f"/autobuilder/capabilities/certifications?capability={capability}&tasks=5")
        assert status == 202, started
        deadline = time.monotonic() + 600
        while request(run, "/autobuilder/capabilities")["certification"]["running"]:
            assert time.monotonic() < deadline, "the certification did not end"
            time.sleep(2)
        results[capability] = request(run, "/autobuilder/capabilities")["certification"]["last"]
    ledger, echo, comment = (results[c] for c in ("fixture:ledger-writer@1", "fixture:echo@1", "fixture:comment@1"))
    assert not ledger["certified"], ledger
    assert not echo["certified"] and all(t["candidate"]["answer"] == "no-change" for t in echo["tasks"]), echo
    assert not comment["certified"] and "the evaluator accepted" in comment["reason"], comment
    assert comment["compiled"] == len(comment["tasks"]), comment
    assert all(t["candidate"]["verdict"] is not None for t in comment["tasks"]), \
        "every compiling answer goes to the evaluator"
    registered = {r["capability"]: r for r in request(run, "/autobuilder/capabilities")["registered"]}
    for name in ("fixture:ledger-writer@1", "fixture:echo@1", "fixture:comment@1"):
        assert registered[name]["status"] == "REGISTERED", registered[name]
    summary = {name: {k: v[k] for k in ("certified", "reason", "compiled", "accepted", "builtInAccepted")}
               | {"tasks": len(v["tasks"])} for name, v in results.items()}
    summary["fixture:comment@1"]["evaluatorSaid"] = [t["candidate"]["evaluatorMessage"] for t in comment["tasks"]]
    return summary


def operate(run):
    """Slice 3: the operator's decisions on the registered, uncertified ledger provider."""
    ledger = "capability=fixture:ledger-writer@1"
    status, promoted = post(run, f"/autobuilder/capabilities/promotions?{ledger}&reason=try")
    assert status == 400 and "no certificate" in promoted["refusedBecause"], promoted
    status, withdrawn = post(run, f"/autobuilder/capabilities/withdrawals?{ledger}&reason=try")
    assert status == 400 and "REGISTERED" in withdrawn["refusedBecause"], withdrawn
    status, revoked = post(run, f"/autobuilder/capabilities/revocations?{ledger}&reason=not+needed")
    assert status == 200 and revoked["ok"], revoked
    status, back = post(run, f"/autobuilder/capabilities/rollbacks?{ledger}&reason=try")
    assert status == 400 and "REVOKED" in back["refusedBecause"], back
    row = {r["capability"]: r for r in request(run, "/autobuilder/capabilities")["registered"]}["fixture:ledger-writer@1"]
    assert row["status"] == "REVOKED", row
    return {"promote": promoted["refusedBecause"], "withdraw": withdrawn["refusedBecause"],
            "revoke": revoked["message"], "rollback": back["refusedBecause"]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("project", type=Path, help="a project with a journal")
    args = parser.parse_args()
    app_jar = args.jar.resolve(strict=True)
    work = Path(tempfile.mkdtemp(prefix="autobuilder-capability-proposal-"))
    print(work, flush=True)
    projects = work / "projects"
    project = projects / "p"
    shutil.copytree(args.project.resolve(strict=True), project, ignore=shutil.ignore_patterns("*.log", "*.lock"))
    folder = work / ".autobuilder" / "capabilities"  # the default folder under the scratch user.home
    jar = provider_jar(app_jar, work, folder, "ledger.jar", "LedgerProvider", "fixture", "ledger-writer", "abc1234")
    provider_jar(app_jar, work, folder, "host.jar", "HostProvider", "autobuilder", "evolution-imitation", None)
    provider_jar(app_jar, work, folder, "echo.jar", "EchoProvider", "fixture", "echo", None, ECHO)
    provider_jar(app_jar, work, folder, "comment.jar", "CommentProvider", "fixture", "comment", None, COMMENT)
    tasks = len(list((project / "meta/capability-tasks").glob("*.json")))
    scope = ["autobuilder.kernel.capability-execution.writable-paths[fixture:ledger-writer@1]=Ledger.txt",
             "autobuilder.kernel.capability-execution.writable-paths[fixture:echo@1]=pom.xml",
             "autobuilder.kernel.capability-execution.writable-paths[fixture:comment@1]=pom.xml"]
    digest = hashlib.sha256(jar.read_bytes()).hexdigest()
    report = {"jarDigest": digest, "recordedTasks": tasks}

    home, run = free_port(), free_port()
    container = docker("run", "--rm", "-d", "-e", "NEO4J_AUTH=none", "-p", "127.0.0.1::7687", "neo4j:5")
    try:
        bolt = docker("port", container, "7687/tcp").rsplit(":", 1)[1]
        wait_for("Neo4j", lambda: docker("exec", container, "cypher-shell", "-a", "bolt://localhost:7687", "RETURN 1"))
        with (work / "console.log").open("w") as console:
            app = start_app(work, projects, app_jar, bolt, home, run, console, scope)
            try:
                wait_for("home", lambda: request(home, "/home/state")["state"] == "IDLE")
                open_project(home, "p")
                listed = request(run, "/autobuilder/capabilities")
                assert listed["jars"] == ["comment.jar", "echo.jar", "host.jar", "ledger.jar"], listed
                assert Path(listed["directory"]) == folder, listed
                status, proposed = post(run, "/autobuilder/capabilities/proposals?jar=ledger.jar&proposedBy=operator")
                assert status == 200 and proposed["proposals"][0]["registered"], proposed
                report["proposal"] = proposed
                status, again = post(run, "/autobuilder/capabilities/proposals?jar=ledger.jar&proposedBy=operator")
                assert status == 400 and "already registered" in again["proposals"][0]["refusedBecause"], again
                status, host = post(run, "/autobuilder/capabilities/proposals?jar=host.jar&proposedBy=operator")
                assert status == 400 and "host's own" in host["proposals"][0]["refusedBecause"], host
                report["refusals"] = [again["proposals"][0]["refusedBecause"], host["proposals"][0]["refusedBecause"]]
                registered = {row["capability"]: row for row in request(run, "/autobuilder/capabilities")["registered"]}
                row = registered["fixture:ledger-writer@1"]
                assert row["status"] == "REGISTERED" and not row["certified"], row
                assert row["implementationDigest"] == digest, row
                assert row["provenance"]["jarDigest"] == digest and row["provenance"]["sourceRevision"] == "abc1234", row
                assert row["provenance"]["proposedBy"] == "operator", row
                report["registered"] = row
                if tasks >= 3:
                    report["certification"] = certify(run)
                report["operator"] = operate(run)
            finally:
                stop(app)
            app = start_app(work, projects, app_jar, bolt, home, run, console, scope)
            try:
                wait_for("home", lambda: request(home, "/home/state")["state"] == "IDLE")
                open_project(home, "p")
                after = {r["capability"]: r for r in request(run, "/autobuilder/capabilities")["registered"]}
                assert after["fixture:ledger-writer@1"]["implementationDigest"] == digest, after
            finally:
                stop(app)
        log = (work / "console.log").read_text()
        assert "was not loaded" not in log, "a capability jar failed to load"
    finally:
        docker("stop", container)
    events = json.loads((project / "meta/kernel/project-events.json").read_bytes())
    report["journalEvents"] = [e["eventType"] for e in events
                               if e["eventType"] in ("CapabilityRegistered", "EvidenceRecorded", "ActorRegistered",
                                                     "AuthorityGranted")][-6:]
    (work / "capability-proposal.json").write_text(json.dumps(report, indent=2) + "\n")
    print(json.dumps(report, indent=2))
    print("Capability proposal in the packaged app passed", flush=True)


if __name__ == "__main__":
    main()
