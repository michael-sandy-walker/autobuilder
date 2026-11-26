#!/usr/bin/env python3
"""M-H: a Claude session reviews the decisions Autobuilder took on its own (T4-FB's record), after the fact.

  python3 scripts/review_decisions.py                      # every project's unreviewed decisions, oldest first
  python3 scripts/review_decisions.py --all                # with the reviewed ones and their reviews
  python3 scripts/review_decisions.py --show <id>          # one decision in full
  python3 scripts/review_decisions.py --review <id> AGREE|DISAGREE|QUESTION "<reason>" [--reviewer <name>] [--project <name>]
  python3 scripts/review_decisions.py --review <id> ... --revises <at of the earlier review>   # a correction
  python3 scripts/review_decisions.py --batch <file> [--dry-run] [--reviewer <name>]
                                                           # many reviews at once: one JSON object per line,
                                                           # {"decision", "assessment", "reason", "project"?, "reviewer"?};
                                                           # every line is checked before any is written

The open topics are numbered (#1 ...) in the listing, oldest first, so a session can walk them with the operator one
by one; the numbers are positions in that listing, not ids -- a review always names the decision's id. Who decided is
the reviewer field: "<model, session>" for a session's own review, "operator" for the operator's, and
"operator, accepting <model, session>'s recommendation" when the operator approved a session's proposal (one by one
or in a batch) -- an approval is not the operator's own reading, and the record says which it was.

Records: each project's (data/<name>/meta/decisions.ndjson: the drafts Autobuilder checked after a run), Autobuilder's
own (.claude-memory/decisions.ndjson: what it did to its roadmap -- tickets created, changed, retracted), and the copy
preflight archives with each run (~/.autobuilder/run-archive/<stamp>/decisions.ndjson) -- so a run whose project state
was moved aside or reset still has its decisions listed (2026-11-23: moving firestarter-controllers' state aside before
two reruns hid ten entries). An entry in both a live record and an archived copy is listed once, from the live one;
a review of an entry known only from an archive is appended beside that copy.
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


ARCHIVE = os.path.expanduser("~/.autobuilder/run-archive")


def records(root=None, archive=None):
    """Every record with its name, its file and its reviews' file: each project's under data/, Autobuilder's own
    beside its roadmap (its decisions on the roadmap's tickets, T4-EZ), and each archived run's copy. The archive is
    read for the repository's own root only, unless one is given."""
    archive = archive if archive is not None else (ARCHIVE if root is None else None)
    root = root or ROOT
    out = []
    for p in sorted(glob.glob(os.path.join(root, "data", "*", RECORD))):
        proj = os.path.dirname(os.path.dirname(p))
        out.append((os.path.basename(proj), p, os.path.join(proj, REVIEWS)))
    own = os.path.join(root, ".claude-memory", "decisions.ndjson")
    if os.path.exists(own):
        out.append(("autobuilder-roadmap", own, os.path.join(root, ".claude-memory", "decision-reviews.ndjson")))
    if archive and os.path.isdir(archive):
        for p in sorted(glob.glob(os.path.join(archive, "*", "decisions.ndjson"))):
            run = os.path.dirname(p)
            target = os.path.join(run, "target.txt")
            name = "?"
            if os.path.exists(target):  # key=value lines (preflight's target.txt); an older one is the bare name
                text = open(target).read()
                kv = dict(l.split("=", 1) for l in text.splitlines() if "=" in l)
                name = kv.get("target") or text.strip().splitlines()[0] if text.strip() else "?"
            out.append((f"{name} (archive {os.path.basename(run)})", p, os.path.join(run, "decision-reviews.ndjson")))
    return out


INVESTIGATION_KINDS = ("TICKET_CREATED", "DRAFT_INVESTIGATED")


def investigated(entry):
    """Whether an investigation of a draft (T4-FE) decided what the entry did. Autobuilder records it
    (`investigated`, T1-HB); an entry written before the field is read by the shape its path left: only an
    investigation creates a ticket or leaves a draft unfiled, and only it cites what it read -- carrying out a review
    writes a retraction, a re-opening or an appended note, citing nothing."""
    if "investigated" in entry:
        return bool(entry["investigated"])
    return entry.get("kind") in INVESTIGATION_KINDS or bool(entry.get("read"))


def needs_review(entry):
    """An entry that carries out a review mechanically (a retraction, a re-opening, an appended review note) is
    reviewed by construction; reviewing it again would start a chain. One that follows a review but rests on a fresh
    investigation -- which ticket a finding goes to, a new ticket, none -- is Autobuilder's own choice and is reviewed
    like any other (T1-HB: `T1-GX#5` appended a finding to an unrelated ticket and was never listed). The operator's
    own finding (T4-FJ) needs no review either -- what Autobuilder made of it does."""
    if entry.get("kind") == "OPERATOR_FINDING":
        return False
    if not str(entry.get("follows") or "").startswith("review of "):
        return True
    return investigated(entry)


def load(root=None, archive=None):
    """Every decision with its record's name and its reviews, oldest first; an entry also in an archived copy is
    listed once, from its live record, with the reviews of both."""
    out, seen = [], {}
    for name, record, reviews_file in records(root, archive):
        reviews = {}
        for r in lines(reviews_file):
            reviews.setdefault(r.get("decision"), []).append(r)
        archived = " (archive " in name
        for e in lines(record):
            key = (e.get("id"), e.get("at"))
            if key in seen:
                seen[key]["reviews"] = seen[key]["reviews"] + reviews.get(e.get("id"), [])
                continue
            d = {"project": name, "reviews_file": reviews_file, "entry": e, "archived": archived,
                 "reviews": reviews.get(e.get("id"), []), "needs_review": needs_review(e)}
            seen[key] = d
            out.append(d)
    return sorted(out, key=lambda d: d["entry"].get("at", ""))


def open_topics(root=None, archive=None):
    """The decisions awaiting a review, oldest first -- the numbered list a session walks with the operator."""
    return [d for d in load(root, archive) if not d["reviews"] and d["needs_review"]]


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


JUDGED = ("KEEP", "CORRECT", "DROP")


def agreement(root=None, archive=None, ds=None):
    """T6-Y: how often the checker's outcome matched the review, from the records (T4-FA's fresh measure, counted by
    hand after each batch until 2026-11-26). The review of a checked draft judges the checker's outcome ("a true
    finding, rightly kept"; "right to throw this away"); what an investigation then made of a kept draft is reviewed
    on its own entry. So per checked draft: its latest AGREE or DISAGREE -- a revision counts, a QUESTION does not --
    AGREE = the outcome held. UNCHECKED is counted apart. Rows by the day of the review."""
    ds = ds if ds is not None else load(root, archive)
    rows = []
    for d in ds:
        e = d["entry"]
        if e.get("kind") != "DRAFT_CHECKED":
            continue
        scored = [r for r in d["reviews"] if assessment(r) in ("AGREE", "DISAGREE")]
        if not scored:
            continue
        r = max(scored, key=lambda x: x.get("at") or "")
        outcome = (e.get("checker") or {}).get("outcome") or "?"
        rows.append({"decision": e.get("id"), "project": d["project"], "outcome": outcome, "review": assessment(r),
                     "day": (r.get("at") or "")[:10],
                     "held": (assessment(r) == "AGREE") if outcome in JUDGED else None})
    return rows


def agreement_text(rows):
    days = {}
    for x in rows:
        days.setdefault(x["day"], []).append(x)
    out = []
    for day in sorted(days) + ["all"]:
        xs = rows if day == "all" else days[day]
        scored = [x for x in xs if x["held"] is not None]
        held = sum(1 for x in scored if x["held"])
        unchecked = sum(1 for x in xs if x["held"] is None)
        out.append(f"{day}: the checker's outcome held in {held} of {len(scored)} scored"
                   f"{f' ({unchecked} UNCHECKED apart)' if unchecked else ''}"
                   + ("" if day == "all" else "; wrong: " + (", ".join(f"{x['decision']} ({x['outcome']}, review "
                      f"{x['review']})" for x in scored if not x["held"]) or "none")))
    return "\n".join(out)


def resolve(decision_id, value, reason, root=None, project=None, archive=None, ds=None):
    """The one decision a review is for, or the reason it cannot be written."""
    if value not in ASSESSMENTS:
        raise SystemExit(f"the assessment must be one of {ASSESSMENTS}")
    if not reason.strip():
        raise SystemExit("a review gives its reason")
    ds = ds if ds is not None else load(root, archive)
    match = [d for d in ds if d["entry"].get("id") == decision_id and (project is None or d["project"] == project)]
    if not match:
        raise SystemExit(f"no decision {decision_id}" + (f" in {project}" if project else ""))
    if len(match) > 1:
        raise SystemExit(f"{decision_id} is in several records ({', '.join(d['project'] for d in match)}): name one with --project")
    return match[0]


def write(d, decision_id, value, reason, reviewer, revises=None):
    """Appends one review. REVISES: the time ('at') of the earlier review of the same decision this one replaces --
    the earlier one stays; the newer one is the one that counts, and Autobuilder follows it like any other review."""
    rec = {"decision": decision_id, "assessment": value, "reason": reason.strip(), "reviewer": reviewer,
           "at": datetime.datetime.now(datetime.timezone.utc).isoformat()}
    if revises:
        if not any(r.get("at") == revises for r in d["reviews"]):
            raise SystemExit(f"{decision_id} has no review at {revises} to revise")
        rec["revises"] = revises
    with open(d["reviews_file"], "a", encoding="utf-8") as f:
        f.write(json.dumps(rec, ensure_ascii=False) + "\n")
    return rec


def review(decision_id, value, reason, reviewer, root=None, project=None, archive=None, revises=None):
    return write(resolve(decision_id, value, reason, root, project, archive), decision_id, value, reason, reviewer,
                 revises)


def batch(rows, reviewer, root=None, archive=None, dry_run=False):
    """Many reviews at once. Every row is checked first (its assessment, its reason, exactly one decision, not already
    reviewed, not twice in the batch); one bad row writes nothing. Returns the written (or, dry, the checked) records."""
    ds = load(root, archive)
    checked, problems, ids = [], [], set()
    for n, r in enumerate(rows, 1):
        did = str(r.get("decision", ""))
        try:
            d = resolve(did, str(r.get("assessment", "")).upper(), str(r.get("reason", "")), project=r.get("project"), ds=ds)
        except SystemExit as e:
            problems.append(f"line {n} ({did}): {e}")
            continue
        if d["reviews"]:
            problems.append(f"line {n} ({did}): already reviewed")
        elif (did, d["project"]) in ids:
            problems.append(f"line {n} ({did}): twice in the batch")
        ids.add((did, d["project"]))
        checked.append((d, did, str(r.get("assessment")).upper(), str(r.get("reason")), r.get("reviewer") or reviewer))
    if problems:
        raise SystemExit("nothing written:\n  " + "\n  ".join(problems))
    if dry_run:
        return [{"decision": did, "assessment": a, "reason": why, "reviewer": who, "record": d["project"]}
                for d, did, a, why, who in checked]
    return [write(d, did, a, why, who) for d, did, a, why, who in checked]


def main(argv):
    reviewer = argv[argv.index("--reviewer") + 1] if "--reviewer" in argv else "claude-session"
    if "--batch" in argv:
        path = argv[argv.index("--batch") + 1]
        rows = [json.loads(l) for l in open(path, encoding="utf-8") if l.strip()]
        for rec in batch(rows, reviewer, dry_run="--dry-run" in argv):
            print(json.dumps(rec, ensure_ascii=False))
        print(("checked, nothing written: " if "--dry-run" in argv else "written: ") + f"{len(rows)} review(s)")
        return
    if "--review" in argv:
        i = argv.index("--review")
        project = argv[argv.index("--project") + 1] if "--project" in argv else None
        revises = argv[argv.index("--revises") + 1] if "--revises" in argv else None
        print(json.dumps(review(argv[i + 1], argv[i + 2].upper(), argv[i + 3], reviewer, project=project,
                                revises=revises)))
        return
    if "--agreement" in argv:
        print(agreement_text(agreement()))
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
    for n, d in enumerate(shown, 1):
        print(("" if "--all" in argv else f"#{n}  ") + short(d))
    print(f"{len(shown)} shown; {len(open_)} of {len(ds)} awaiting a review")


if __name__ == "__main__":
    main(sys.argv[1:])
