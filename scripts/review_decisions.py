#!/usr/bin/env python3
"""M-H: a Claude session reviews the decisions Autobuilder took on its own (T4-FB's record), after the fact.

  python3 scripts/review_decisions.py                      # every project's unreviewed decisions, oldest first
  python3 scripts/review_decisions.py --all                # with the reviewed ones and their reviews
  python3 scripts/review_decisions.py --show <id>          # one decision in full
  python3 scripts/review_decisions.py --review <id> AGREE|DISAGREE|QUESTION "<reason>" [--reviewer <name>] [--project <name>]

Records: each project's (data/<name>/meta/decisions.ndjson: the drafts Autobuilder checked after a run) and
Autobuilder's own (.claude-memory/decisions.ndjson: what it did to its roadmap -- tickets created, changed, retracted).
Autobuilder follows a review at its next proposal, or at once with POST /autobuilder/propose/reviews or
ProposeCommand --follow-reviews: DISAGREE on a ticket it created retracts it; on a draft its checker did not keep,
makes the ticket after all; QUESTION and AGREE are appended to the ticket.

A record is Autobuilder's and is only read here. A review is APPENDED beside it (decision-reviews.ndjson); nothing
is ever rewritten.
"""
import datetime
import glob
import json
import os
import sys

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
RECORD = "meta/decisions.ndjson"
REVIEWS = "meta/decision-reviews.ndjson"
ASSESSMENTS = ("AGREE", "DISAGREE", "QUESTION")


def assessment(r):
    """A review's assessment; reviews appended before 2026-11-22 carry it under their first key name."""
    return r.get("assessment") or r.get("v" + "erdict")


def lines(path):
    if not os.path.exists(path):
        return []
    out = []
    for line in open(path, encoding="utf-8"):
        line = line.strip()
        if not line:
            continue
        try:
            out.append(json.loads(line))
        except ValueError:
            pass  # a torn line stays as it is
    return out


def records(root=None):
    """Every record with its name, its file and its reviews' file: each project's under data/, and Autobuilder's own
    beside its roadmap (its decisions on the roadmap's tickets, T4-EZ)."""
    root = root or ROOT
    out = []
    for p in sorted(glob.glob(os.path.join(root, "data", "*", RECORD))):
        proj = os.path.dirname(os.path.dirname(p))
        out.append((os.path.basename(proj), p, os.path.join(proj, REVIEWS)))
    own = os.path.join(root, ".claude-memory", "decisions.ndjson")
    if os.path.exists(own):
        out.append(("autobuilder-roadmap", own, os.path.join(root, ".claude-memory", "decision-reviews.ndjson")))
    return out


def needs_review(entry):
    """An entry that carries out a review (Autobuilder following one) is reviewed by construction; reviewing it again
    would start a chain."""
    return not str(entry.get("follows") or "").startswith("review of ")


def load(root=None):
    """Every decision with its record's name and its reviews, oldest first."""
    out = []
    for name, record, reviews_file in records(root):
        reviews = {}
        for r in lines(reviews_file):
            reviews.setdefault(r.get("decision"), []).append(r)
        for e in lines(record):
            out.append({"project": name, "reviews_file": reviews_file, "entry": e,
                        "reviews": reviews.get(e.get("id"), []), "needs_review": needs_review(e)})
    return sorted(out, key=lambda d: d["entry"].get("at", ""))


def run_text(run):
    """The run by its shared ids; an entry written before 2026-11-22 named it in one string."""
    if not isinstance(run, dict):
        return str(run)
    if run.get("label"):
        return run["label"]
    out = f"{run.get('project')} started {run.get('started')}"
    return out + (f" (archive {run['archive']})" if run.get("archive") else "") + (f" {run['lineage']}" if run.get("lineage") else "")


def short(d):
    e = d["entry"]
    chk = (e.get("checker") or {}).get("outcome", "-")
    rv = ", ".join(assessment(r) for r in d["reviews"]) or "unreviewed"
    tickets = ", ".join(e.get("tickets") or []) or "-"
    return (f"{e.get('id')}  {e.get('at', '')[:19]}  {d['project']}  {e.get('kind')}  checker={chk}  [{rv}]\n"
            f"    on: {e.get('on')}\n    tickets: {tickets}")


def full(d):
    e = d["entry"]
    out = [short(d), f"    run: {run_text(e.get('run'))}   revises: {e.get('revises')}", "    decision:"]
    out += ["      " + l for l in str(e.get("decision")).splitlines()]
    out.append(f"    why: {e.get('why')}")
    for r in e.get("read") or []:
        out.append(f"    read {'ok ' if r.get('holds') else 'NOT'} {r.get('source')}:{r.get('line')}: {str(r.get('text'))[:200]}")
    for o in (e.get("checker") or {}).get("objections") or []:
        out.append("    objection: " + o.replace("\n", " ")[:300])
    for r in d["reviews"]:
        out.append(f"    REVIEW {assessment(r)} by {r.get('reviewer')} at {r.get('at', '')[:19]}: {r.get('reason')}")
    return "\n".join(out)


def review(decision_id, value, reason, reviewer, root=None, project=None):
    if value not in ASSESSMENTS:
        raise SystemExit(f"the assessment must be one of {ASSESSMENTS}")
    if not reason.strip():
        raise SystemExit("a review gives its reason")
    match = [d for d in load(root) if d["entry"].get("id") == decision_id and (project is None or d["project"] == project)]
    if not match:
        raise SystemExit(f"no decision {decision_id}" + (f" in {project}" if project else ""))
    if len(match) > 1:
        raise SystemExit(f"{decision_id} is in several records ({', '.join(d['project'] for d in match)}): name one with --project")
    rec = {"decision": decision_id, "assessment": value, "reason": reason.strip(), "reviewer": reviewer,
           "at": datetime.datetime.now(datetime.timezone.utc).isoformat()}
    with open(match[0]["reviews_file"], "a", encoding="utf-8") as f:
        f.write(json.dumps(rec, ensure_ascii=False) + "\n")
    return rec


def main(argv):
    reviewer = argv[argv.index("--reviewer") + 1] if "--reviewer" in argv else "claude-session"
    if "--review" in argv:
        i = argv.index("--review")
        project = argv[argv.index("--project") + 1] if "--project" in argv else None
        print(json.dumps(review(argv[i + 1], argv[i + 2].upper(), argv[i + 3], reviewer, project=project)))
        return
    if "--show" in argv:
        did = argv[argv.index("--show") + 1]
        for d in load():
            if d["entry"].get("id") == did:
                print(full(d))
        return
    ds = load()
    open_ = [d for d in ds if not d["reviews"] and d["needs_review"]]
    shown = ds if "--all" in argv else open_
    for d in shown:
        print(short(d))
    print(f"{len(shown)} shown; {len(open_)} of {len(ds)} awaiting a review")


if __name__ == "__main__":
    main(sys.argv[1:])
