#!/usr/bin/env python3
"""Propose a candidate provider jar in the packaged app (T4-MO slice 1 check).

Builds a small evolution provider against the capability contract inside the packaged jar, puts it in the
capabilities folder of a scratch home, copies a project, and runs the packaged app against a disposable Neo4j:
the folder lists the jar; proposing it registers the provider in the project journal as the proposer's candidate,
pinned to the jar's digest, with its provenance; proposing it again and proposing a jar in the host's own namespace
are refused; registered is not selectable; after a restart the jar is loaded again at startup.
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
        return new CapabilityResult.Success<>(new Unusable("a fixture", null), List.of(), Map.of());
    }}
}}
"""


def provider_jar(app_jar, work, folder, jar_name, cls, namespace, name, revision):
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
    source.write_text(PROVIDER.format(cls=cls, ns=namespace, name=name))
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
    digest = hashlib.sha256(jar.read_bytes()).hexdigest()
    report = {"jarDigest": digest}

    home, run = free_port(), free_port()
    container = docker("run", "--rm", "-d", "-e", "NEO4J_AUTH=none", "-p", "127.0.0.1::7687", "neo4j:5")
    try:
        bolt = docker("port", container, "7687/tcp").rsplit(":", 1)[1]
        wait_for("Neo4j", lambda: docker("exec", container, "cypher-shell", "-a", "bolt://localhost:7687", "RETURN 1"))
        with (work / "console.log").open("w") as console:
            app = start_app(work, projects, app_jar, bolt, home, run, console)
            try:
                wait_for("home", lambda: request(home, "/home/state")["state"] == "IDLE")
                open_project(home, "p")
                listed = request(run, "/autobuilder/capabilities")
                assert listed["jars"] == ["host.jar", "ledger.jar"], listed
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
            finally:
                stop(app)
            app = start_app(work, projects, app_jar, bolt, home, run, console)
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
