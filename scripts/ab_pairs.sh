#!/bin/bash
# ab_pairs.sh -- an on/off experiment on one setting: pairs of capped live runs of one target, one build, the
# arms alternating which goes first (A B, B A, A B, ...) so drift over the hours falls on both arms alike.
#
# Usage: scripts/ab_pairs.sh <target> <minutes> <pairs> "<A flags>" "<B flags>"
#   flags are PREFLIGHT_EXTRA_FLAGS for that arm ("" = the defaults)
#
# Each run: preflight live (it builds the jar from the tree and records build= in target.txt), early_stop.sh beside it
# once the run answers on 8081 -- the same rule for both arms. The ledger gets one line per run:
#   pair=<n> arm=<A|B> flags=<...> run_dir=<dir> terminal=<...> smoke=<...>
# The last line is always  AB: DONE|STOPPED pairs=<n> ledger=<path>
# Writes its own PID to <ledger>.pid: a watcher follows that, not $! of a setsid wrapper.
set -u
cd "$(dirname "$0")/.." || exit 1
TGT="${1:?usage: ab_pairs.sh <target> <minutes> <pairs> <A flags> <B flags>}"
MIN="${2:?minutes}"; PAIRS="${3:?pairs}"; FLAGS_A="${4-}"; FLAGS_B="${5-}"
STAMP=$(date +%Y-%m-%d_%H-%M-%S)
LEDGER="/tmp/preflight_runs/ab-$STAMP.ledger"
mkdir -p /tmp/preflight_runs
echo $$ > "$LEDGER.pid"
echo "# ab pairs $STAMP target=$TGT minutes=$MIN pairs=$PAIRS A='$FLAGS_A' B='$FLAGS_B'" > "$LEDGER"
say() { echo "[ab $(date +%H:%M:%S)] $*"; }

run_one() { # pair arm flags
    local pair="$1" arm="$2" flags="$3"
    local launchlog="/tmp/preflight_runs/ab-$STAMP-p$pair-$arm.log"
    say "pair $pair arm $arm: launching (flags: ${flags:-none}; log: $launchlog)"
    PREFLIGHT_TARGET="$TGT" PREFLIGHT_EXTRA_FLAGS="$flags" \
        setsid nohup scripts/preflight.sh live "$MIN" > "$launchlog" 2>&1 < /dev/null &
    local launcher=$!
    # early_stop once THIS run answers (its log is rotated at launch; the watcher binds to the new head).
    local waited=0
    until curl -sf -o /dev/null http://localhost:8081/autobuilder/status 2>/dev/null; do
        grep -q "^PREFLIGHT:" "$launchlog" 2>/dev/null && break
        sleep 15; waited=$((waited + 15))
        [ "$waited" -gt 900 ] && break
    done
    if ! grep -q "^PREFLIGHT:" "$launchlog" 2>/dev/null && [ "$waited" -le 900 ]; then
        setsid nohup scripts/early_stop.sh "$TGT" > "/tmp/preflight_runs/ab-$STAMP-p$pair-$arm.early_stop.log" 2>&1 < /dev/null &
        say "pair $pair arm $arm: early_stop started"
    fi
    while ! grep -q "^PREFLIGHT:" "$launchlog" 2>/dev/null; do
        if ! kill -0 "$launcher" 2>/dev/null; then sleep 5; grep -q "^PREFLIGHT:" "$launchlog" 2>/dev/null || break; fi
        sleep 30
    done
    local line run_dir terminal smoke
    line=$(grep "^PREFLIGHT:" "$launchlog" | tail -1)
    run_dir=$(echo "$line" | grep -oE '\brun=[^ )]*' | cut -d= -f2)
    terminal=$(echo "$line" | grep -o 'terminal=[^ )]*' | cut -d= -f2)
    smoke=$(grep '^smoke=' "$run_dir/summary.txt" 2>/dev/null | cut -d= -f2-)
    echo "pair=$pair arm=$arm flags=${flags:-none} run_dir=${run_dir:-none} terminal=${terminal:-none} smoke=${smoke:-?}" >> "$LEDGER"
    say "pair $pair arm $arm: terminal=${terminal:-none} smoke=${smoke:-?} run_dir=${run_dir:-none}"
    case "${terminal:-none}" in
        none|model-unavailable|jvm-died*|silent-*) return 1 ;;
    esac
    return 0
}

for pair in $(seq 1 "$PAIRS"); do
    if [ $((pair % 2)) -eq 1 ]; then order="A B"; else order="B A"; fi
    for arm in $order; do
        flags="$FLAGS_A"; [ "$arm" = B ] && flags="$FLAGS_B"
        if ! run_one "$pair" "$arm" "$flags"; then
            echo "# stopped: the environment or the launch failed in pair $pair arm $arm" >> "$LEDGER"
            echo "AB: STOPPED pairs=$pair ledger=$LEDGER"
            exit 0
        fi
    done
done
echo "AB: DONE pairs=$PAIRS ledger=$LEDGER"
