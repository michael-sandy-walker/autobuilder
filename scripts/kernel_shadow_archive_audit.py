#!/usr/bin/env python3
"""Summarize disagreements with the historical build-and-model rule.

Archived events provide leads for diagnosis. Exact candidate manifests and full
opinion records are required for an authoritative replay.
"""

import argparse
from collections import Counter, defaultdict
import json
from pathlib import Path
import re
from statistics import mean


def weighted_verdict(model, opinions):
    """Approximate the default vote path using the weights present in the archive."""
    groups = defaultdict(list)
    for _, state, weight in opinions:
        if state and state != "NOT_EVALUATED" and isinstance(weight, (int, float)):
            groups[state].append(weight)
    ranked = sorted(((mean(weights), state) for state, weights in groups.items()), reverse=True)
    if not ranked:
        return model
    strongest, state = ranked[0]
    if strongest >= 0.6 and (len(ranked) == 1 or strongest - ranked[1][0] >= 0.15):
        return state
    return model


def audit(root):
    counts = Counter()
    for path in sorted(root.glob("*/logs/behaviour.ndjson")):
        cycles = defaultdict(lambda: defaultdict(list))
        for record in re.split(r"(?m)(?=^\{)", path.read_text()):
            if not record.strip():
                continue
            event = json.loads(record)
            cycles[event.get("cycleId")][event["event"]].append(event.get("payload") or {})

        for cycle, events in cycles.items():
            builds = [event for event in events["build_fix_attempt"]
                      if event.get("source") in {"probe", "inner-loop"}]
            if not builds:
                continue
            negotiated = events["mutation_negotiated"]
            for decision in negotiated:
                fingerprint = decision.get("mutationId")
                models = [event for event in events["mutation_scored"] if event.get("mutationId") == fingerprint]
                if not fingerprint or len(models) != 1:
                    continue
                if sum(event.get("mutationId") == fingerprint for event in negotiated) != 1:
                    continue
                counts["paired"] += 1
                model = models[0].get("llmState")
                build = builds[-1].get("outcome")
                final = decision.get("finalState")
                if (build == "COMPILE_OK" and model == "ACCEPTED") == (final == "ACCEPTED"):
                    continue
                overrides = decision.get("overrides") or []
                if "StagedTestFailureHeuristic" in overrides:
                    category = "staged test veto"
                elif "TestProgressCheck" in overrides and any(
                    event.get("verdict") == "BETTER" for event in events["test_delta"]
                ):
                    category = "suite progress"
                elif "OriginatingGateCheck" in overrides:
                    category = "originating gate"
                else:
                    category = "other"
                    opinions = [
                        (event.get("heuristic"), event.get("state"), event.get("weight"))
                        for event in events["heuristic_result"] if event.get("mutationId") == fingerprint
                    ]
                    print(path.parents[1].name, cycle, model, final, build, overrides, opinions,
                          "weighted-only=" + str(weighted_verdict(model, opinions)))
                counts[category] += 1
    return dict(counts)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data_root", type=Path)
    print(json.dumps(audit(parser.parse_args().data_root), sort_keys=True))
