#!/usr/bin/env python3
"""M-H part 2: the operator's requests, from the Observatory, for a Claude session's recommendation on open topics.

  python3 scripts/nudges.py            # the nudges still waiting for a recommendation, oldest first
  python3 scripts/nudges.py --all      # with the answered ones
  python3 scripts/nudges.py --watch    # for a running session (Claude Code's Monitor): one line per waiting nudge,
                                       # then one per new one as it is appended; re-arm when the monitor expires

process/reviews/nudges.ndjson, one JSON object per line: {"decision", "project", "at", "by": "operator", "note"?}.
A nudge carries the decision's id and its record's name, never text from a run or a draft: the session reads the
decision itself (scripts/review_decisions.py --show <id>) and its sources. "note" is the operator's own words.
A nudge is answered once a recommendation for the same decision is written to process/reviews/recommendations.ndjson
after it -- nothing is marked or deleted; the next session to start reads what is still waiting.

The session only RECOMMENDS in answer: it appends to recommendations.ndjson and never confirms or reviews.
"""
import json
import os
import sys
import time

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")


def _lines(path):
    if not os.path.isfile(path):
        return []
    out = []
    with open(path, encoding="utf-8", errors="replace") as f:
        for line in f:
            try:
                v = json.loads(line)
            except ValueError:
                continue
            if isinstance(v, dict):
                out.append(v)
    return out


def load(root=None):
    """Every nudge, oldest first, each with 'answered': a recommendation for its decision written at or after it."""
    base = os.path.join(root or ROOT, "process", "reviews")
    recs = {}
    for r in _lines(os.path.join(base, "recommendations.ndjson")):
        if r.get("decision"):
            recs.setdefault(r["decision"], []).append(str(r.get("at") or ""))
    out = []
    for n in _lines(os.path.join(base, "nudges.ndjson")):
        if n.get("decision"):
            n["answered"] = any(at >= str(n.get("at") or "") for at in recs.get(n["decision"], []))
            out.append(n)
    return out


def waiting(root=None):
    return [n for n in load(root) if not n["answered"]]


def line(n):
    note = f' -- the operator\'s note: "{n["note"]}"' if n.get("note") else ""
    return f'NUDGE {n["decision"]} in {n.get("project") or "?"} (asked {str(n.get("at"))[:19]}){note}'


def main(argv):
    if "--watch" in argv:
        seen = set()
        while True:
            for n in waiting():
                key = (n["decision"], n.get("project"), n.get("at"))
                if key not in seen:
                    seen.add(key)
                    print(line(n), flush=True)
            time.sleep(5)
    rows = load() if "--all" in argv else waiting()
    if not rows:
        print("no nudge waiting")
    for n in rows:
        print(line(n) + (" [answered]" if n["answered"] else ""))


if __name__ == "__main__":
    main(sys.argv[1:])
