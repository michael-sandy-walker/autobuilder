#!/bin/bash
# carry_ticket.sh -- T4-FG: Autobuilder carries one roadmap ticket through, from one command, with no step of a session
# or the operator in between. Start it detached (setsid nohup ... &), like preflight.
#
#   1. select   CarryCommand select: the ticket, why, what was passed over, the files, the check -- recorded
#               (TICKET_SELECTED) before any code exists, appended to the chosen ticket;      -> selection.json
#   2. cut      carry_case.py: a change target cut from the PINNED commit around those files   -> data/<case>/bootstrap
#   3. run      preflight live on that target, adopted, its goal the target's seed             -> a run stamp
#   4. evidence carry_conclude.py: the run's FINAL tree on the pinned commit, both full suites  -> evidence.json
#   5. outcome  CarryCommand conclude: closed or left open, appended to the ticket, recorded
#
# Usage: scripts/carry_ticket.sh [rev=HEAD] [minutes=60]
# The attempt's files: ~/.autobuilder/carry-through/<attempt>/ (selection.json, case.txt, run.txt, evidence.json,
# carry.patch, carry.log). The patch is never applied to the repository's src/ (rule 9).
# Exit 0 when an outcome was recorded (closed or left open), 1 when the attempt stopped before one.
set -uo pipefail
REPO="$(cd "$(dirname "$0")/.." && pwd)"
REV="${1:-HEAD}"
MINUTES="${2:-60}"
ATTEMPT=$(date +%Y-%m-%d_%H-%M-%S)
DIR="$HOME/.autobuilder/carry-through/$ATTEMPT"
mkdir -p "$DIR"
exec > >(tee -a "$DIR/carry.log") 2>&1
say(){ echo "[carry $(date +%H:%M:%S)] $*"; }
JAR="$REPO/target/autobuilder-1.0.1-SNAPSHOT.jar"
carry(){ java -Dautobuilder.log.root="$DIR/logs" -Dloader.main=com.walpro.autobuilder.core.carry.CarryCommand \
    -cp "$JAR" org.springframework.boot.loader.launch.PropertiesLauncher "$@"; }
# A step that ends the attempt before a run still leaves an outcome on the ticket: evidence naming the reason.
stop_with(){
    say "stopping before a run: $1"
    python3 - "$DIR" "$1" <<'PY'
import json, os, sys
d, why = sys.argv[1:]
sel = json.load(open(os.path.join(d, 'selection.json')))
json.dump({'ticket': sel['ticket'], 'pinned': sel['pinned'], 'run': None, 'error': why,
           'graded_tree': 'none: the attempt stopped before a run'}, open(os.path.join(d, 'evidence.json'), 'w'), indent=2)
PY
    carry conclude "$REPO" "$DIR" | tee "$DIR/conclude.out"
    exit 1
}

say "attempt $ATTEMPT from $REV, run budget ${MINUTES} min, files in $DIR"
[ -f "$JAR" ] || { say "no jar at $JAR -- build first"; exit 1; }
# preflight runs only when no Autobuilder JVM is alive (its G1). Checked before anything is recorded, so an attempt
# that cannot run leaves no selection behind. The home app is the operator's to stop.
[ "$("$REPO/scripts/autobuilder_up.sh")" = down ] || { say "an Autobuilder JVM is running (the home app?) -- preflight would refuse; stop it first"; exit 1; }

# 1. select
carry select "$REPO" "$REV" "$ATTEMPT" "$DIR" --spring.profiles.active=dev-auto,fast | tee "$DIR/select.out"
grep -q '^CARRY-SELECT: decision=.* valid=true' "$DIR/select.out" || { say "no selection that holds (recorded)"; exit 1; }
TICKET=$(python3 -c "import json,sys; print(json.load(open(sys.argv[1]))['ticket'])" "$DIR/selection.json")

# 2. cut
CASE="carry-$(echo "$TICKET" | tr 'A-Z' 'a-z')-${ATTEMPT:5:5}-${ATTEMPT:11:5}"
CASE="${CASE//_/-}"
echo "$CASE" > "$DIR/case.txt"
python3 "$REPO/scripts/carry_case.py" "$DIR/selection.json" "$CASE" | tee "$DIR/cut.out"
grep -q '^CARRY-CUT: refused' "$DIR/cut.out" && stop_with "the cut was refused -- $(grep '^CARRY-CUT' "$DIR/cut.out" | sed 's/^CARRY-CUT: refused -- //')"
"$REPO/scripts/prepare_module_change.sh" "$CASE" "$REPO/data/$CASE/output" > "$DIR/prepare.out" 2>&1 \
    || stop_with "the cut's tree could not be prepared (see prepare.out)"

# 3. run: adopted, its goal the case's seed, as every change target runs
PREFLIGHT_TARGET="$CASE" PREFLIGHT_EXTRA_FLAGS="--autobuilder.start.mode=ADOPT_PROJECT" \
    "$REPO/scripts/preflight.sh" live "$MINUTES" > "$DIR/preflight.log" 2>&1 &
PF=$!
"$REPO/scripts/post_adopted_goal.sh" "$CASE" "$REPO/data/$CASE/bootstrap/seed.txt" > "$DIR/goal.out" 2>&1 \
    || say "the goal step did not confirm (see goal.out); the run will be judged as it ends"
wait $PF
STAMP=$(grep -o 'run_dir /tmp/preflight_runs/[0-9_-]*' "$DIR/preflight.log" | head -1 | awk -F/ '{print $NF}')
[ -n "$STAMP" ] || stop_with "preflight named no run (see preflight.log)"
echo "$STAMP" > "$DIR/run.txt"
say "run $STAMP: $(tail -1 "$DIR/preflight.log")"
# run -> ticket: the run's archive names the attempt and the ticket it worked for
[ -d "$HOME/.autobuilder/run-archive/$STAMP" ] && cp "$REPO/data/$CASE/bootstrap/carry.json" "$HOME/.autobuilder/run-archive/$STAMP/carry.json"

# 4. evidence on the final tree, 5. the outcome
python3 "$REPO/scripts/carry_conclude.py" "$DIR" "$CASE" "$STAMP" || say "the evidence step reported a problem (recorded in evidence.json)"
carry conclude "$REPO" "$DIR" | tee "$DIR/conclude.out"
say "done: $(grep -o 'decision=.*' "$DIR"/conclude.out 2>/dev/null || true)"
exit 0
