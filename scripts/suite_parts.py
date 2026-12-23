#!/usr/bin/env python3
"""The whole test suite in four Maven runs side by side: compile once, then the four lower modules, and the
application's tests in three parts balanced by the times of the last run (target/surefire-reports).

Tests that share something outside their own JVM (a Spring context, Neo4j, a port, test-root) stay in one part.
Prints each part's totals and failing tests; exit 1 on any failure. Compare the total with the expected count.
Never beside a live run or another build in this checkout.

Usage: scripts/suite_parts.py <directory for the parts' output>
"""
import re
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LOWER = ["autobuilder-kernel", "autobuilder-contracts", "autobuilder-infrastructure", "autobuilder-cognition"]
APP = "autobuilder-application"
SHARED = re.compile(r"@SpringBootTest|@DataNeo4jTest|@DataJpaTest|@ContextConfiguration|SpringApplication|Testcontainers"
                    r"|GraphDatabase\.driver|Neo4jContainer|ServerSocket|HttpServer|test-root")
TEST_NAME = re.compile(r"(Test.*|.*(Test|Tests|TestCase|IT))\.java")
FLAGS = ["-Dmaven.main.skip=true", "-Dmaven.resources.skip=true", "-Dmaven.compiler.useIncrementalCompilation=false",
         "-Dsurefire.failIfNoSpecifiedTests=false"]


def last_time(qualified):
    report = ROOT / "target/surefire-reports" / f"TEST-{qualified}.xml"
    if not report.exists():
        return 0.5
    found = re.search(r'<testsuite [^>]*\btime="([\d.,]+)"', report.read_text(errors="replace")[:4000])
    return float(found.group(1).replace(",", "")) if found else 0.5


def application_parts():
    source = ROOT / APP / "src/test/java"
    shared, own = [], []
    for f in source.rglob("*.java"):
        if TEST_NAME.fullmatch(f.name):
            name = ".".join(f.relative_to(source).with_suffix("").parts)
            (shared if SHARED.search(f.read_text(errors="replace")) else own).append((last_time(name), name))
    parts = [[sum(t for t, _ in shared), [n for _, n in shared]], [0.0, []], [0.0, []]]
    for t, name in sorted(own, reverse=True):
        least = min(parts, key=lambda p: p[0])
        least[0] += t
        least[1].append(name)
    return [names for _, names in parts]


def main():
    out = Path(sys.argv[1])
    out.mkdir(parents=True, exist_ok=True)
    start = time.time()
    compiled = subprocess.run(["mvn", "-o", "-q", "test-compile"], cwd=ROOT, capture_output=True, text=True)
    if compiled.returncode:
        print(compiled.stdout[-4000:])
        return 1
    print(f"compiled in {time.time() - start:.0f}s", flush=True)
    commands = {"lower": ["-pl", ",".join(LOWER)]}
    for i, names in enumerate(application_parts()):
        commands[f"app{i}"] = ["-pl", APP, "-am", "-Dtest=" + ",".join(names)]
    running = {}
    for part, args in commands.items():
        log = open(out / f"{part}.log", "w")
        running[part] = subprocess.Popen(["mvn", "-o", "-B", "test", "-Dmaven.test.failure.ignore=true", *FLAGS, *args],
                                         cwd=ROOT, stdout=log, stderr=subprocess.STDOUT)
    total = [0, 0, 0, 0]
    bad = False
    for part, process in running.items():
        code = process.wait()
        text = (out / f"{part}.log").read_text(errors="replace")
        # Maven's total per module carries no time and no class name.
        sums = [0, 0, 0, 0]
        for m in re.finditer(r"Tests run: (\d+), Failures: (\d+), Errors: (\d+), Skipped: (\d+)\s*$", text, re.M):
            sums = [a + int(b) for a, b in zip(sums, m.groups())]
        total = [a + b for a, b in zip(total, sums)]
        print(f"{part}: run {sums[0]}, failures {sums[1]}, errors {sums[2]}, skipped {sums[3]}, exit {code}", flush=True)
        if code or sums[1] or sums[2] or not sums[0]:
            bad = True
            print("\n".join(l for l in text.splitlines() if l.startswith("[ERROR]"))[:4000], flush=True)
    print(f"SUITE: run {total[0]}, failures {total[1]}, errors {total[2]}, skipped {total[3]}, {time.time() - start:.0f}s")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
