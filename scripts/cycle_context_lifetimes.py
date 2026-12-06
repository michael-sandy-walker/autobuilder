#!/usr/bin/env python3
"""T4-MC: list CycleContextData fields by lifetime and by the classes that write them.

Each cycle's context starts as previous.toBuilder() in CycleContextCoordinator.prepareRuntimeContext,
so a field lives across cycles unless that builder chain or ContextLineageTracker.enrichLineage
sets it. "rebuilt" = set there every cycle; "carried" = survives into the next cycle unless a writer
changes it. Writers are classes that call the field's with...() method, outside the record and the
two classes that rebuild it. Reads the source; prints Markdown.

Usage: python3 scripts/cycle_context_lifetimes.py [--carried-only]
"""
import os
import re
import sys

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "src", "main", "java",
                    "com", "walpro", "autobuilder")


def read(*parts):
    with open(os.path.join(ROOT, *parts), encoding="utf-8") as handle:
        return handle.read()


def main():
    record = read("core", "lifecycle", "CycleContextData.java")
    body = record[record.index("public record CycleContextData("):]
    body = body[:body.index(") {")]
    fields = re.findall(r"^\s+[\w<>,.? ]+?\s(\w+),?\s*(?://.*)?$", body, re.M)

    coordinator = read("core", "lifecycle", "CycleContextCoordinator.java")
    chain = coordinator[coordinator.index("CycleContextData base ="):
                        coordinator.index("return Optional.of(lineageTracker.enrichLineage")]
    lineage = read("core", "lifecycle", "ContextLineageTracker.java")
    lineage = lineage[lineage.index("enrichLineage("):]

    def wither(field):
        return r"\.with" + field[0].upper() + field[1:] + r"\("

    sources = {}
    for directory, _, names in os.walk(ROOT):
        for name in names:
            if name.endswith(".java") and name[:-5] not in (
                    "CycleContextData", "CycleContextCoordinator", "ContextLineageTracker"):
                with open(os.path.join(directory, name), encoding="utf-8") as handle:
                    sources[name[:-5]] = handle.read()

    carried_only = "--carried-only" in sys.argv
    print("| Field | Lifetime | Written by |")
    print("|---|---|---|")
    for field in fields:
        rebuilt = re.search(r"\.\s*" + field + r"\(", chain) or re.search(wither(field), lineage)
        if carried_only and rebuilt:
            continue
        writers = sorted(cls for cls, text in sources.items() if re.search(wither(field), text))
        print(f"| `{field}` | {'rebuilt' if rebuilt else 'carried'} | {', '.join(writers) or '(none)'} |")


if __name__ == "__main__":
    main()
