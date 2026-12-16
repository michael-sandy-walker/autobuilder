"""A goal's metadata with its definition under the keys it was stored under before 2026-12-16.

Since then a GoalStack goal keeps its definition in typed fields (acceptanceCriteria, origin, planning) and its
metadata holds working state only (T4-MD). Archived runs still hold the older form. stored_metadata(goal) reads
either form the way the older one looked, so a script that read goal["metadata"]["acceptanceCriteria"] keeps
working on both. Mirrors LegacyGoalDefinition.asLegacyTree.
"""


def stored_metadata(goal):
    md = dict((goal or {}).get("metadata") or {})
    if not isinstance(goal, dict):
        return md
    criteria = goal.get("acceptanceCriteria")
    if criteria:
        md["acceptanceCriteria"] = criteria
    origin = goal.get("origin")
    if isinstance(origin, str):
        md["subgoalOrigin"] = origin.lower()
    planning = goal.get("planning")
    if isinstance(planning, dict):
        for key, stored in (("inputId", "inputId"), ("sourceGoalId", "sourceGoalId"), ("earnedBy", "earnedBy"),
                            ("rationale", "planRationale"), ("subsumptionReason", "subsumptionReason")):
            if isinstance(planning.get(key), str):
                md[stored] = planning[key]
        if planning.get("undefinedSymbols"):
            md["undefinedSymbols"] = ",".join(planning["undefinedSymbols"])
        if planning.get("criteriaBinding"):
            md["criteriaBinding"] = planning["criteriaBinding"]
        item = planning.get("workItem")
        if isinstance(item, dict):
            for key, stored in (("originatingGate", "originatingGate"), ("claim", "bootClaim"),
                                ("blockerType", "blockerType")):
                if isinstance(item.get(key), str):
                    md[stored] = item[key]
            if item.get("claimedCriteria"):
                md["bootClaimCriteria"] = item["claimedCriteria"]
            if item.get("intentCheck"):
                md["intentCheckItem"] = "true"
        if planning.get("letGoWithObjectiveMet"):
            md["letGoWithObjectiveMet"] = True
    return md
