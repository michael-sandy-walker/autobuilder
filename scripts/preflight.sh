#!/bin/bash
# preflight.sh — one-command validation for autobuilder changes, safe for autonomous driving.
#
# Usage:  scripts/preflight.sh quick          # stage scenarios + targeted tests (~1 min, no model)
#         scripts/preflight.sh full           # full suite + opt-in layer-2 evals (needs local model)
#         scripts/preflight.sh live [minutes] # capped live dev-auto run (default 90), watcher,
#                                             # terminal classification, dual smoke, run_dir preservation
#
# T6-A dual smoke (summary.txt / PREFLIGHT line): live mode reports TWO scores.
#   smoke=            score of the run's FINAL files (unchanged meaning — past runs stay comparable)
#   smoke_preserved=  score of the best compiling artifact the run saved
#   preserved_source= where that copy came from:
#                       loop-preserved            in-process T4-CA hook fired THIS run (honest halt)
#                       reconstructed:<cycle>     offline re-selection over THIS run's snapshots
#                       reconstruction-uncompilable  no snapshot compiled offline
#                       no-eligible-snapshot      nothing passed the run-relative bar
#                       none                      no preserved copy and no snapshots to select from
#                       …-after-stale-loop-copy   T6-F: a copy inherited from an EARLIER run was
#                                                 present and correctly ignored; the score above
#                                                 comes from this run's own snapshots instead
#
# Machine-readable result: the LAST line is always
#         PREFLIGHT: PASS|FAIL mode=<mode> [failures: ...]
# Everything the driver needs is in that line + the preserved run_dir dir it names.
#
# HARD SAFETY GATES (violations of these burned real runs — do not remove):
#   G1  No repo mvn while ANY autobuilder JVM is alive (rotates live logs, can reset the live
#       GoalStack). quick/full refuse to run; live kills only what it started.
#   G2  Live mode probes the local model BEFORE launching (an orphaned generation in the model
#       queue kills the next JVM at context refresh).
#   G3  Live mode resolves the run's OWN timestamped log files after launch (the unsuffixed
#       logs/behaviour.ndjson can be rotated away mid-run; a glob EXCLUDES the current run).

set -u
cd "$(dirname "$0")/.." || exit 1
REPO="$PWD"
MODE="${1:-quick}"
FAILURES=()

say() { echo "[preflight] $*"; }
fail_out() {
    echo "PREFLIGHT: FAIL mode=$MODE failures: ${FAILURES[*]}"
    exit 1
}
pass_out() {
    echo "PREFLIGHT: PASS mode=$MODE $*"
    exit 0
}

autobuilder_jvms() {
    # /proc cmdline scan — pgrep self-matches (runbook trap).
    #
    # The process must ALSO be a JVM. Matching the jar name alone matches anything that merely
    # MENTIONS it: on 2026-07-30 a session's own run monitor checked liveness by grepping for the
    # jar name, so its shells carried the pattern in their command lines and this guard reported
    # five live JVMs when none existed, blocking a relaunch. That is the same self-match family the
    # runbook records twice already, one level up — the fix is to require the thing being counted
    # to be the thing we care about, not a string about it.
    for p in /proc/[0-9]*/cmdline; do
        pid="${p#/proc/}"; pid="${pid%/cmdline}"
        [ "$(cat "/proc/$pid/comm" 2>/dev/null)" = "java" ] || continue
        # Matches BOTH ways this application is started, which is the point of a safety gate.
        # 2026-09-03: the jar pattern alone missed an IntelliJ run configuration — an IDE launch
        # uses a classpath and a main class, never the jar — so a live JVM was invisible here. A
        # session then launched three runs that each failed to bind port 8081 and, not noticing,
        # read the IDE's older instance instead. G1 exists to stop a repo mvn beside a live run;
        # against an IDE-launched run it was not stopping anything.
        if tr '\0' ' ' < "$p" 2>/dev/null \
                | grep -qE 'autobuilder-.*-SNAPSHOT\.jar|com\.walpro\.autobuilder\.AutobuilderApplication'; then
            echo "$pid"
        fi
    done
}

guard_no_jvm() {
    local alive
    alive=$(autobuilder_jvms)
    if [ -n "$alive" ]; then
        say "G1 VIOLATION: autobuilder JVM(s) alive: $alive — mvn would rotate live logs / reset live state"
        FAILURES+=("jvm-alive:$alive")
        fail_out
    fi
}

probe_model() {
    local url model effort t0 t1
    url=$(grep -A4 '^llm:' autobuilder-application/src/main/resources/application.yml | grep 'url:' | grep -v '^\s*#' | awk '{print $2}')
    model=$(grep -A8 '^llm:' autobuilder-application/src/main/resources/application.yml | grep 'model:' | grep -v '^\s*#' | awk '{print $2}')
    # The launched JVM honours LLM_API_URL / LLM_API_MODEL (Spring relaxed binding), so the probe
    # must too, or it gates a hosted endpoint on the health of a local one the run never calls.
    url="${LLM_API_URL:-$url}"
    model="${LLM_API_MODEL:-$model}"
    local auth=()
    [ -n "${OPENAI_API_KEY:-}" ] && auth=(-H "Authorization: Bearer $OPENAI_API_KEY")
    # Probe with the DEPLOYED reasoning budget, and count hidden reasoning as an answer.
    # 2026-08-22: the probe asked for a 5-token reply and sent no budget, so on a reasoning-capable
    # model (qwen3.8) all five tokens went to hidden reasoning, `content` came back empty, and a
    # healthy endpoint was reported unreachable — the gate was testing something the app never does.
    # Unique key in the file, so no -A offset to keep in sync with the block above.
    effort=$(grep -E '^[[:space:]]*reasoning-effort:[[:space:]]*[^[:space:]]' autobuilder-application/src/main/resources/application.yml \
        | grep -v '^[[:space:]]*#' | head -1 | awk '{print $2}')
    local effort_field=""
    [ -n "$effort" ] && effort_field=",\"reasoning_effort\":\"$effort\""
    # Two calls: the first absorbs a model LOAD, the second is the one timed.
    # 2026-08-22: a series run died here on model-slow:18559ms that was purely 17 GB coming off
    # disk (an eval run had just evicted the model). The gate exists to catch an ORPHANED
    # GENERATION still occupying the endpoint -- that condition makes BOTH calls slow, while a
    # cold load only makes the first one slow. Timing the second tells the two apart; timing the
    # first cannot, and cost a run.
    local probe_body
    probe_body="{\"model\":\"$model\",\"messages\":[{\"role\":\"user\",\"content\":\"Say OK\"}],\"max_tokens\":16$effort_field}"
    ask() {
        curl -s --max-time 120 "$url" -H 'Content-Type: application/json' "${auth[@]}" -d "$probe_body" \
            | python3 -c "import json,sys; m=json.load(sys.stdin)['choices'][0]['message']; print(((m.get('content') or '') + (m.get('reasoning') or '')).strip())" 2>/dev/null
    }
    local warm
    warm=$(ask)
    if [ -z "$warm" ]; then
        say "G2: model at $url did not answer (warm-up call)"
        FAILURES+=("model-unreachable")
        return 1
    fi
    t0=$(date +%s%N)
    local out
    out=$(ask)
    t1=$(date +%s%N)
    local ms=$(( (t1 - t0) / 1000000 ))
    if [ -z "$out" ]; then
        say "G2: model at $url did not answer"
        FAILURES+=("model-unreachable")
        return 1
    fi
    if [ "$ms" -gt 15000 ]; then
        say "G2: model answered but took ${ms}ms — likely an orphaned generation in the queue; do NOT launch"
        FAILURES+=("model-slow:${ms}ms")
        return 1
    fi
    say "model probe OK (${ms}ms)"
    return 0
}

# T6-A: build + boot + run the behaviour smoke against ONE artifact tree. Echoes the smoke
# script's last line ("SMOKE: n/23") on success, or a failure token (no-pom / artifact-build-failed
# / no-jar / boot-failed). Used for both the final-files score and the preserved score. Reads the
# caller's $run_dir and $smoke_script (dynamic scope).
# Autobuilder's OWN log lines: those that open with the logger's timestamp. A prompt or a model answer is logged
# on the lines after its "[USR]" / "[LLM RESPONSE]" line, so quoted source and quoted log text never start one.
# Every state read below reads only these: run 2026-11-23_22-49-12 was ended as GOAL_FULFILLED by a test the
# model proposed ("// Set up a root goal and a child that will be marked COMPLETED"); over the 617 archived
# runs every marker match outside these lines was quoted text (source, an investigator's quote), none an event.
own_log() { grep -aE '^[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9:.]+ \[' "$1"; }
# T6-T: the loop's log after its last rewind. A halt line the loop backed out of with a rewind (T4-DQ) is
# not a terminal: field52 run 1 (2026-10-08_17-40-20) was stopped at its first "Root goal exhausted" while
# the loop was rewinding instead of halting, so neither the path it went back to nor its final preserve ran.
post_rewind_log() {
    local own last
    own=$(own_log "$1")
    last=$(printf '%s\n' "$own" | grep -n 'T4-DQ: REWOUND to' | tail -1 | cut -d: -f1)
    printf '%s\n' "$own" | tail -n +"$(( ${last:-0} + 1 ))"
}
# The loop halts in one place, and says so there, after the rewind was declined (AutobuilderService).
loop_halted() { post_rewind_log "$1" | grep -q 'System is paused (cycle'; }
# T6-W: true when the run on target dir $1 says it is waiting for a goal (an adopted tree with no goal, T4-CQ).
# The target path in the answer keeps another app on the port from being taken for this run.
awaiting_goal() {
    curl -s -m 10 "http://localhost:8081/autobuilder/start-state" 2>/dev/null | python3 -c "
import sys, json
try:
    s = json.load(sys.stdin)
except Exception:
    sys.exit(1)
sys.exit(0 if s.get('awaitingGoal') is True and s.get('targetPath') == sys.argv[1] else 1)" "$(cd "$1" && pwd)"
}

build_boot_smoke() {
    local tree="$1" port="$2" tag="$3"
    [ -f "$tree/pom.xml" ] || { echo "no-pom"; return; }
    ( cd "$tree" && mvn -q clean package -DskipTests > "$run_dir/${tag}-build.log" 2>&1 )
    if [ $? -ne 0 ]; then echo "artifact-build-failed"; return; fi
    local ajar
    ajar=$(ls "$tree"/target/*.jar 2>/dev/null | head -1)
    # T4-EC: a multi-module build has its jars in its modules (the yardstick finds the build root from one).
    [ -f "$tree/.run-module" ] && ajar=$(ls "$tree/$(cat "$tree/.run-module")"/target/*.jar 2>/dev/null | grep -v original | head -1)
    [ -n "$ajar" ] || ajar=$(ls "$tree"/*/target/*.jar 2>/dev/null | grep -v original | head -1)
    [ -n "$ajar" ] || { echo "no-jar"; return; }
    # T4-DD item 3: the yardstick must ask the question the TARGET's completion model licenses.
    # A tool that runs and terminates never prints a readiness banner and is never there to hold a
    # port, so the serving path below scored every such artifact `boot-failed` — a FALSE ZERO in
    # the ledger regardless of how correct it was (measured on the CLI target: 12/12 by hand,
    # boot-failed in the record). The smoke script is handed the artifact itself and does its own
    # invoking. Default is `serving`, so every existing target and every archived row is unchanged.
    local mode="${PREFLIGHT_SMOKE_MODE:-serving}"
    local result
    if [ "$mode" = "terminating" ]; then
        "$smoke_script" "$ajar" > "$run_dir/${tag}-smoke.txt" 2>"$run_dir/${tag}-boot.log"
        result=$(tail -1 "$run_dir/${tag}-smoke.txt")
        echo "${result:-smoke-failed}"
        return
    fi
    java -jar "$ajar" --server.port="$port" > "$run_dir/${tag}-boot.log" 2>&1 &
    local apid=$!
    sleep 14
    if grep -q 'Started' "$run_dir/${tag}-boot.log"; then
        # T6-K: keep the per-check PASS/FAIL lines, not just the total. The standing rule is to
        # compare failing check SETS and never totals — the score is a stateful chain in which one
        # missing controller costs 8 points and makes two checks pass spuriously — but only the
        # total was ever written down, so the rule was unfollowable after the fact and re-deriving
        # a set meant rebuilding and booting a preserved artifact. Runs 2026-08-01 18-36-18 (16/23)
        # and 19-29-42 (21/23) could not be compared for exactly this reason.
        "$smoke_script" "http://localhost:$port" > "$run_dir/${tag}-smoke.txt" 2>/dev/null
        result=$(tail -1 "$run_dir/${tag}-smoke.txt")
    else
        result="boot-failed"
    fi
    kill "$apid" 2>/dev/null
    echo "${result:-boot-failed}"
}

# T6-A: does this artifact tree's SOURCES compile? (mvn compile == JavacDirectProbe COMPILE_OK) —
# the offline equivalent of PreservedArtifactService's preserve-time verification walk. A stamped
# buildResult can be stale (injected writes never face a build), so a reconstruction candidate is
# trusted only if it actually compiles here. Note: compiling is NOT the same as packageable — a
# tree can compile yet fail `mvn package` at repackage (no main class); that is still the run's
# best saved copy, and its smoke_preserved then honestly reads artifact-build-failed.
compiles() {
    local tree="$1" tag="$2"
    [ -f "$tree/pom.xml" ] || return 1
    ( cd "$tree" && mvn -q clean compile > "$run_dir/${tag}-compile.log" 2>&1 )
}

run_quick() {
    guard_no_jvm
    say "stage scenarios + gate/closure/verification tests"
    FILE_BASE_PATH=data/firestarter mvn -q test \
        -Dtest='PreservedRunRegressionScenarioTest,RootConvergenceTrackerTest,GiveUpEdgeScenarioTest,GoalPlannerServiceClosureTest,CriteriaGroundingServiceTest,CriteriaVerificationServiceTest,AutobuilderServiceTest,WiringFactsAnalyzerTest' \
        > /tmp/preflight_quick.log 2>&1
    if [ $? -ne 0 ]; then
        grep -E '<<< (FAILURE|ERROR)|Tests run.*Failures: [1-9]' /tmp/preflight_quick.log | head -5
        FAILURES+=("quick-tests (log: /tmp/preflight_quick.log)")
        fail_out
    fi
    pass_out "(stage scenarios + targeted tests green)"
}

run_full() {
    guard_no_jvm
    say "full suite"
    FILE_BASE_PATH=data/firestarter mvn -q test > /tmp/preflight_full.log 2>&1
    if [ $? -ne 0 ]; then
        grep -E '<<< (FAILURE|ERROR)' /tmp/preflight_full.log | head -5
        FAILURES+=("full-suite (log: /tmp/preflight_full.log)")
        fail_out
    fi
    if probe_model; then
        say "layer-2 verifier eval (live model)"
        T5AF_VERIFIER_EVAL=1 FILE_BASE_PATH=data/firestarter mvn -q test \
            -Dtest='CompletionVerifierPrecisionEvalTest' > /tmp/preflight_eval.log 2>&1 \
            || { FAILURES+=("layer2-eval (log: /tmp/preflight_eval.log)"); fail_out; }
        grep -E 'precision|recall' /tmp/preflight_eval.log | head -4
    else
        say "model unreachable — layer-2 evals SKIPPED (suite itself green)"
        FAILURES=()
    fi
    pass_out "(full suite green)"
}

run_live() {
    local minutes="${2:-90}"
    local stamp run_dir jar pid t_end
    # T4-CK: target selection. PREFLIGHT_TARGET names the target dir (the FILE_BASE_PATH the
    # app evolves); PREFLIGHT_SMOKE the matching behaviour-smoke script. Defaults preserve the
    # firestarter setup exactly; the unit-suite modes are target-independent and stay untouched.
    # PREFLIGHT_TARGET names a target; targets live under data/. Keeping it a NAME rather than a
    # path means every existing invocation, doc and archived target.txt row stays valid and
    # comparable across the run corpus, which is T6-N's evidence base.
    local target_name="${PREFLIGHT_TARGET:-firestarter}"
    local target="data/$target_name"
    # T4-DG: a target declares its own yardstick in bootstrap/yardstick — "<script> [mode]".
    # Passing it by hand is how run 2026-08-28_16-35-37 came to be scored with smoke_cli.sh (12
    # checks) against the QUOTED-fields seed: a full 12/12 on a suite that never tests quoted
    # fields, while the same artifact scores 18/19 on the right one. An explicit PREFLIGHT_SMOKE
    # still wins, so nothing that already works changes.
    local declared_smoke="" declared_mode=""
    if [ -z "${PREFLIGHT_SMOKE:-}" ] && [ -f "$target/bootstrap/yardstick" ]; then
        local decl
        decl=$(grep -vE '^\s*#|^\s*$' "$target/bootstrap/yardstick" | head -1)
        if [ -n "$decl" ] && [ "$decl" != "(none)" ]; then
            declared_smoke="$REPO/$(echo "$decl" | awk '{print $1}')"
            declared_mode=$(echo "$decl" | awk '{print $2}')
            say "yardstick declared by target: $(basename "$declared_smoke") ${declared_mode:-serving}"
        elif [ "$decl" = "(none)" ]; then
            say "target declares NO yardstick — any smoke score for it is meaningless by design"
        fi
    fi
    local smoke_script="${PREFLIGHT_SMOKE:-${declared_smoke:-$REPO/scripts/smoke23.sh}}"
    [ -n "$declared_mode" ] && [ -z "${PREFLIGHT_SMOKE_MODE:-}" ] && export PREFLIGHT_SMOKE_MODE="$declared_mode"
    stamp=$(date +%Y-%m-%d_%H-%M-%S)
    run_dir="/tmp/preflight_runs/$stamp"
    mkdir -p "$run_dir"
    echo "target=$target_name" > "$run_dir/target.txt"
    # Which VERSION of the toy case this run faced (scripts/toycase_version.py; the user, 2026-09-27: toy cases
    # are versioned, so runs stay comparable as the code they are cut from moves on). A bootstrap changed
    # without a new version is recorded as such, never silently as the old version.
    if toycase=$(python3 "$(dirname "$0")/toycase_version.py" check "$target_name" 2>/dev/null); then
        echo "$toycase" >> "$run_dir/target.txt"
    else
        echo "${toycase:-toycase=$target_name unversioned}" >> "$run_dir/target.txt"
        say "WARNING: ${toycase:-$target_name has no toy-case version} -- run scripts/toycase_version.py bump $target_name --reason ..."
    fi

    guard_no_jvm
    probe_model || fail_out

    say "building jar"
    mvn -q package -DskipTests > "$run_dir/build.log" 2>&1 \
        || { FAILURES+=("jar-build (log: $run_dir/build.log)"); fail_out; }
    jar=$(ls target/autobuilder-*-SNAPSHOT.jar | head -1)
    # Which BUILD this run measures, beside the target and toy-case version above, so the ledger
    # can compare runs of one build on one case instead of mixing builds and cases by month.
    # "-dirty" marks a jar built with uncommitted product code: such a run is not reproducible
    # from the hash alone.
    echo "build=$(git -C "$REPO" rev-parse --short HEAD 2>/dev/null)$(git -C "$REPO" diff --quiet HEAD -- src pom.xml ':(glob)autobuilder-*/**' 2>/dev/null || echo -dirty)" \
        >> "$run_dir/target.txt"

    say "launching capped live run (${minutes} min): defaults${PREFLIGHT_EXTRA_FLAGS:+ + extra: $PREFLIGHT_EXTRA_FLAGS}"
    # The run uses the code's defaults: the flags this used to pass (depth-first decomposition, admission
    # cap 6, subgoal retries, divide on exhaustion, the structure query) are the defaults since
    # 2026-10-04, so the jar alone runs what was measured.
    # PREFLIGHT_EXTRA_FLAGS: space-separated extra --spring properties, so an A/B arm can vary ONE
    # setting while keeping all of preflight's safety machinery
    # (model probe, watcher, run_dir capture). Recorded into the run_dir for provenance. Empty by default.
    echo "${PREFLIGHT_EXTRA_FLAGS:-(none)}${PREFLIGHT_HALT_WAITS_FOR_LOOP:+ PREFLIGHT_HALT_WAITS_FOR_LOOP=$PREFLIGHT_HALT_WAITS_FOR_LOOP}" > "$run_dir/extra_flags.txt"
    # T6-V: a yardstick result left behind by an earlier run must never be read as this run's.
    rm -f "$target/meta/yardstick-result.txt"
    # T6-V: the propose step (T4-FC) runs AFTER the yardstick scored the run (below), not inside the run's JVM,
    # which this script stops at the terminal.
    FILE_BASE_PATH="$target" nohup java -jar "$jar" \
        --spring.profiles.active=dev-auto,fast \
        --autobuilder.run.budget-minutes="$minutes" \
        --autobuilder.propose.at-run-end=false \
        ${PREFLIGHT_EXTRA_FLAGS:-} \
        > "$run_dir/console.log" 2>&1 &
    pid=$!
    echo "$pid" > "$run_dir/jvm.pid"   # scripts/stop_run.sh stops the run by this pid, and says so in STOPPED.txt
    say "pid $pid — run_dir $run_dir"
    # T6-W: an adopted tree with no goal waits for one (T4-CQ). Three runs held the machine 15 minutes each and ended
    # silent with zero cycles because nobody posted it (2026-11-04_15-46-47, 2026-11-15_23-24-24, 2026-11-22_21-34-53).
    # So: a target with a tracked seed gets its seed posted here (scripts/post_adopted_goal.sh, output in post-goal.log);
    # PREFLIGHT_GOAL_BY_OPERATOR=1 leaves the goal to the operator as before; with neither, or once the post has
    # failed, a run still waiting for its goal ends as "waiting-for-goal" within two minutes.
    local goal_by="" poster=""
    if [[ " ${PREFLIGHT_EXTRA_FLAGS:-} " == *" --autobuilder.start.mode=ADOPT_PROJECT "* ]]; then
        if [ "${PREFLIGHT_GOAL_BY_OPERATOR:-0}" = 1 ]; then
            goal_by="operator"
        elif [ -f "$target/bootstrap/seed.txt" ]; then
            goal_by="seed"
            ( "$REPO/scripts/post_adopted_goal.sh" "$target_name" "$target/bootstrap/seed.txt" > "$run_dir/post-goal.log" 2>&1
              echo $? > "$run_dir/post-goal.exit" ) &
            poster=$!
        else
            goal_by="nobody"
        fi
        say "adopted run: goal_by=$goal_by (seed = preflight posts bootstrap/seed.txt, log post-goal.log)"
        echo "goal_by=$goal_by" >> "$run_dir/target.txt"
    fi
    # The goal can no longer arrive: nobody posts it, or the post ended without setting it.
    no_goal_coming() {
        case "$goal_by" in
            nobody) return 0 ;;
            seed) [ -f "$run_dir/post-goal.exit" ] && [ "$(cat "$run_dir/post-goal.exit")" != 0 ] ;;
            *) return 1 ;;
        esac
    }
    sleep 30
    kill -0 "$pid" 2>/dev/null || { FAILURES+=("jvm-died-at-startup (see $run_dir/console.log)"); fail_out; }
    local terminal="deadline"
    if [ "$goal_by" = nobody ]; then
        # Bounded so the whole wait stays under two minutes from launch; an app that has a goal, or is still booting
        # by then, goes on into the watch below, which checks again every minute.
        local goal_wait_end=$(( $(date +%s) + 80 ))
        while [ "$(date +%s)" -lt "$goal_wait_end" ]; do
            awaiting_goal "$target" && { terminal="waiting-for-goal"; break; }
            kill -0 "$pid" 2>/dev/null || break
            sleep 5
        done
    fi

    # G3: resolve THIS run's log files (newest matching the launch window), not the unsuffixed pair.
    local applog behlog
    applog=$(ls -t "$target"/logs/autobuilder*.log 2>/dev/null | head -1)
    behlog=$(ls -t "$target"/logs/behaviour*.ndjson 2>/dev/null | head -1)
    say "live logs: $applog / $behlog"

    t_end=$(( $(date +%s) + minutes * 60 ))
    [ "$terminal" = "waiting-for-goal" ] && t_end=0
    while [ "$(date +%s)" -lt "$t_end" ]; do
        sleep 60
        if [ -n "$goal_by" ] && no_goal_coming && awaiting_goal "$target"; then terminal="waiting-for-goal"; break; fi
        # A JVM stopped on purpose (scripts/stop_run.sh writes STOPPED.txt first) is recorded as stopped, not died.
        kill -0 "$pid" 2>/dev/null || { if [ -f "$run_dir/STOPPED.txt" ]; then terminal="jvm-stopped"; else terminal="jvm-died"; fi; break; }
        if own_log "$applog" | grep -qE 'Result: GOAL_FULFILLED|root .* marked COMPLETED'; then
            terminal="GOAL_FULFILLED"
            # Let the framework FINISH its terminal processing before the kill: the fulfilled
            # marker prints mid-tick, but the pause branch (system_paused event + fulfilled
            # end report) runs on the NEXT tick — after interpretation's LLM call, which can
            # take a minute. A fulfilled run once got killed in that window and its lineage
            # terminal record stayed the PARENT's halt end report. Wait for the pause line
            # (bounded by the run deadline + a short grace so a wedged tick can't hang us).
            local settle_end=$(( $(date +%s) + 180 ))
            # The pause LINE is the start of that branch, not its end: preservation (T4-CA, a
            # verification build) and the end report (T4-CD) run after it. Run 2026-09-23_21-22-40
            # was killed at the pause line, before its preserve finished, and shipped a
            # preserved copy from 20 minutes earlier that did not boot (smoke 23/23 final,
            # boot-failed preserved). So wait for the end report -- the branch's last step,
            # logged whether it was written or failed -- AFTER the pause line.
            while [ "$(date +%s)" -lt "$t_end" ] && [ "$(date +%s)" -lt "$settle_end" ]; do
                own_log "$applog" | awk '/Goal fulfilled\. Pausing/{p=1} p && /T4-CD: run end report w/{f=1} END{exit !f}' && break
                kill -0 "$pid" 2>/dev/null || break
                sleep 10
            done
            break
        fi
        # An operator's POST /autobuilder/pause (scripts/early_stop.sh stops a run whose yardstick
        # stopped improving): the run is scored and archived like any other, under its own name.
        if own_log "$applog" | grep -q 'pause: reason=user-pause'; then terminal="operator-stop"; break; fi
        # T6-T: every halt below is read from the log after the last rewind, and only once the loop
        # has actually halted -- a halt line followed by a rewind is the loop going back, not ending.
        # Then wait, bounded, for the end report (the halt branch's last step, after its preserve),
        # as the fulfilled path above does, so the copy taken at the halt is the one archived.
        # PREFLIGHT_HALT_WAITS_FOR_LOOP=0 restores the behaviour before 2026-10-09 for ablation runs: the first
        # halt line anywhere in the log ends the run at once, rewind or not, with no wait for the end report.
        local old_halt=0
        if [ "${PREFLIGHT_HALT_WAITS_FOR_LOOP:-1}" = 0 ] \
                && own_log "$applog" | grep -qE 'Root goal exhausted|root .* marked GIVEN_UP|Pausing — manual input required|stagnation-runaway|root convergence stall|Pausing for review|build-blocked-deadlock|Exhaustion runaway detected|run end report written \('; then
            old_halt=1
        fi
        if [ "$old_halt" = 1 ] || { [ "${PREFLIGHT_HALT_WAITS_FOR_LOOP:-1}" != 0 ] && loop_halted "$applog"; }; then
            local post="$run_dir/post-rewind.log"
            if [ "$old_halt" = 1 ]; then
                own_log "$applog" > "$post"
            else
                local halt_settle_end=$(( $(date +%s) + 180 ))
                while [ "$(date +%s)" -lt "$halt_settle_end" ]; do
                    post_rewind_log "$applog" | grep -q 'T4-CD: run end report w' && break
                    kill -0 "$pid" 2>/dev/null || break
                    sleep 10
                done
                post_rewind_log "$applog" > "$post"
            fi
            if grep -qE 'Root goal exhausted|root .* marked GIVEN_UP' "$post"; then terminal="GOAL_EXHAUSTED"; break; fi
            if grep -qE 'Pausing — manual input required|stagnation-runaway' "$post"; then terminal="PAUSED"; break; fi
            # T5-BE: the loop's own brake halting is an HONEST terminal, not a deadline/silence.
            # Key on the exhaustion-halt markers only (a fulfilled run also pauses, but the
            # GOAL_FULFILLED check above breaks first). Stop promptly instead of idling to the cap.
            if grep -qE 'root convergence stall|Pausing for review|build-blocked-deadlock|Exhaustion runaway detected' "$post"; then
                # 2026-07-17 run 2 was misclassified deadline: its halt line is
                # "Exhaustion runaway detected: ... Escalating to root exhaustion" — none of the
                # prior patterns. Prose marker maps to the pausedReason spelling for the run_dir.
                hreason=$(grep -oE 'root-convergence-stall|root convergence stall|build-blocked-deadlock|Exhaustion runaway detected' "$post" | tail -1)
                hreason=${hreason/Exhaustion runaway detected/exhaustion-runaway}
                # 2026-08-24 run 00-07-06 recorded a bare honest-halt: RootConvergenceTracker writes
                # the reason with SPACES at the moment it fires, the hyphenated token exists only in
                # the end report, and that run was killed before the report was written. Reading the
                # halt EVENT rather than a downstream report is what makes the reason survive.
                hreason=${hreason/root convergence stall/root-convergence-stall}
                # Prose token missing for this flavor (e.g. planner-output-truncated's "Pausing
                # for review") → the end-report line names the true reason for every flavor.
                if [ -z "$hreason" ]; then
                    hreason=$(grep -oE 'run end report written \([a-z][a-z-]*' "$post" | tail -1 | sed 's/.*(//')
                fi
                terminal="honest-halt${hreason:+:$hreason}"
                break
            fi
            # T4-CD single-home catch-all: the run end report is written exactly once per pause
            # episode and its log line names the real pausedReason for EVERY halt flavor — so any
            # honest halt classifies from this one line instead of a prose pattern per flavor
            # (the 12:56 run halted empty-backlog-injection-limit, matched nothing above, and
            # idled to a misleading silent-955s that stopped a healthy run series as ENVIRONMENT).
            # The GOAL_FULFILLED check above breaks first on fulfilled runs.
            if grep -q 'run end report written (' "$post"; then
                hreason=$(grep -oE 'run end report written \([a-z][a-z-]*' "$post" | tail -1 | sed 's/.*(//')
                terminal="honest-halt${hreason:+:$hreason}"
                break
            fi
            # Halted, and none of the above names how: still a halt, never a deadline.
            terminal="PAUSED"
            break
        fi
        # T1-FL: 3+ consecutive breaker opens with no successful response between them = the
        # local model has been continuously unreachable through escalating cooldowns — an
        # ENVIRONMENT terminal (check ollama), not a framework one. With auto-resume the app
        # log keeps updating during a dead-model stretch, so the silence check alone would
        # let such a run idle to the cap as a misleading "deadline".
        local deadOpens
        deadOpens=$(awk '/LLM circuit breaker OPEN/{co++} /circuit breaker closed after successful/{co=0} END{print co+0}' <(own_log "$applog"))
        [ "$deadOpens" -ge 3 ] && { terminal="model-unavailable"; break; }
        local age=$(( $(date +%s) - $(stat -c %Y "$applog") ))
        [ "$age" -gt 900 ] && { terminal="silent-${age}s"; break; }
    done

    # T6-T: a deadline reached with the loop's own test run passing on its tree, and the root not closed, is
    # "objective-met" -- the last objective line the loop logged decides (the user, 2026-10-18: "call it what it is").
    if [ "$terminal" = "deadline" ] \
        && [ "$(own_log "$applog" | grep -oE 'T6-T: OBJECTIVE (NOT )?MET' | tail -1)" = "T6-T: OBJECTIVE MET" ]; then
        terminal="objective-met"
    fi

    say "terminal: $terminal — preserving run_dir + stopping JVM"
    cp "$applog" "$run_dir/autobuilder.log" 2>/dev/null
    cp "$behlog" "$run_dir/behaviour.ndjson" 2>/dev/null
    cp "$target"/meta/GoalStack.json "$run_dir/GoalStack.json" 2>/dev/null
    cp -r "$target"/output "$run_dir/artifact" 2>/dev/null
    # T4-CA: capture the preserved best-verified artifact when the halt produced one
    cp -r "$target"/meta/preserved-artifact "$run_dir/preserved-artifact" 2>/dev/null
    cp "$target"/meta/preserved-artifact-provenance.json "$run_dir/" 2>/dev/null
    # T4-CD slice 2: capture the run end report (terminal self-description) when one was written
    cp "$target"/meta/run-end-report.json "$run_dir/" 2>/dev/null
    kill "$pid" 2>/dev/null; sleep 5; kill -9 "$pid" 2>/dev/null
    # T6-W: a goal post still waiting must not outlive its run and post into the next one on the same port.
    [ -n "$poster" ] && { pkill -P "$poster" 2>/dev/null; kill "$poster" 2>/dev/null; }

    # T5-BD: capture the graph's current content alongside the log/GoalStack/output run_dir —
    # the primary store (Neo4j) was being silently overwritten by the next run with nothing
    # preserved. Online, non-disruptive (no db stop/restart); best-effort (never fails the run).
    "$REPO/scripts/dump_graph.sh" "$run_dir" 2>&1 | sed 's/^/[preflight] /' || true

    # T4-CI phase 2: run-health table vs the population of labeled-healthy prior runs —
    # organic "is this shape normal" context (never gates; a table, not an alarm).
    python3 "$REPO/scripts/run_profile.py" --report "$run_dir" \
        --baseline /tmp/preflight_runs --labels "$REPO/scripts/run_labels.json" \
        > "$run_dir/health_report.txt" 2>&1 || true
    tail -1 "$run_dir/health_report.txt" | sed 's/^/[preflight] /' || true

    # Ground truth: build, boot, smoke — the score of the run's FINAL files (meaning unchanged, so
    # past runs stay comparable per T6-A).
    local smoke="skipped"
    if [ -f "$run_dir/artifact/pom.xml" ]; then
        say "ground truth: building + booting the FINAL artifact"
        smoke=$(build_boot_smoke "$run_dir/artifact" 8085 artifact)
    fi

    # T6-A: score the best saved/compiling version alongside the final files. smoke= is the final
    # files (above); smoke_preserved= is the score of the best compiling artifact the run saved.
    # Two sources: (a) an HONEST HALT already ran the in-process T4-CA hook and left
    # meta/preserved-artifact/ (captured to the run_dir) — score that copy directly; (b) a TIME-LIMIT
    # run / external kill left no preserved copy (the hook never fired) — reconstruct the hook's
    # selection offline over the snapshots the killed run left on disk, then score the reconstruction.
    # Which of the two scores becomes the headline number is decided later over a batch scored both ways.
    # T6-F: `preserved-artifact/` and its provenance SURVIVE ACROSS RUNS, so existence says
    # nothing about which run produced the copy. Before this check, an inherited copy was scored
    # as the run's own and the reconstruction below — the path that exists for killed runs — was
    # skipped (observed 2026-07-26: runs 3 and 4 both reported a copy written at the end of run 2,
    # while run 3's own tree was the lineage's first bootable artifact). Attribution is by cycle
    # id, not timestamps; `unknown` is treated as stale because an unattributable copy must not be
    # reported as this run's.
    local smoke_preserved="none" preserved_source="none"
    local loop_copy="absent" stale_note=""
    if [ -f "$run_dir/preserved-artifact/pom.xml" ]; then
        loop_copy=$(python3 "$REPO/scripts/preserved_freshness.py" \
            --provenance "$run_dir/preserved-artifact-provenance.json" \
            --run-log "$run_dir/autobuilder.log" 2>/dev/null || echo "unknown:check-failed")
        say "T6-F: loop-preserved copy is $loop_copy"
    fi
    case "$loop_copy" in fresh:*) : ;; absent) : ;; *) stale_note="-after-stale-loop-copy" ;; esac

    if [ "$loop_copy" != "absent" ] && [ -z "$stale_note" ]; then
        preserved_source="loop-preserved"
        say "T6-A: scoring the loop-preserved artifact (in-process hook fired this run)"
        smoke_preserved=$(build_boot_smoke "$run_dir/preserved-artifact" 8086 preserved)
    elif [ -d "$target/snapshots" ]; then
        say "T6-A: no usable loop-preserved copy (terminal=$terminal, copy=$loop_copy) — reconstructing from THIS run's snapshots"
        local provarg=()
        [ -f "$run_dir/preserved-artifact-provenance.json" ] && provarg=(--provenance "$run_dir/preserved-artifact-provenance.json")
        local probe_order=()
        mapfile -t probe_order < <(python3 "$REPO/scripts/select_preserved.py" "$target/snapshots" "${provarg[@]}" --run-log "$run_dir/autobuilder.log" 2>"$run_dir/preserved-select.log")
        sed 's/^/[preflight] /' "$run_dir/preserved-select.log" 2>/dev/null
        if [ "${#probe_order[@]}" -eq 0 ]; then
            preserved_source="no-eligible-snapshot$stale_note"
        else
            local selected="" cyc
            for snap in "${probe_order[@]}"; do
                cyc=$(basename "$snap")
                if compiles "$snap" "preserved-$cyc"; then selected="$snap"; break; fi
                say "T6-A: snapshot $cyc stamped compilable but fails offline compile — walking to an older merge-anchored candidate"
            done
            if [ -z "$selected" ]; then
                preserved_source="reconstruction-uncompilable$stale_note"
            else
                preserved_source="reconstructed:$(basename "$selected")$stale_note"
                rm -rf "$run_dir/preserved-reconstructed" 2>/dev/null
                cp -r "$selected" "$run_dir/preserved-reconstructed" 2>/dev/null
                say "T6-A: reconstructed preserved artifact from $(basename "$selected") — scoring it"
                smoke_preserved=$(build_boot_smoke "$selected" 8086 preserved)
            fi
        fi
    fi
    say "T6-A: smoke=$smoke smoke_preserved=$smoke_preserved preserved_source=$preserved_source"

    # Fix-marker census — activation counts for the shipped mechanisms.
    {
        echo "terminal=$terminal"
        echo "smoke=$smoke"
        echo "smoke_preserved=$smoke_preserved"
        echo "preserved_source=$preserved_source"
        # T6-K: WHICH checks failed, not just how many. A total cannot be compared across runs
        # (one absent controller moves eight checks at once and flips two the wrong way), so the
        # set is what any honest comparison needs. Emitted as the bare check numbers of the
        # PRESERVED artifact — the same tree smoke_preserved scored — and absent rather than empty
        # when nothing was scored, so "no failures" and "not measured" stay distinguishable.
        if [ -s "$run_dir/preserved-smoke.txt" ]; then
            echo "smoke_failed_checks=$(sed -n 's/^FAIL \[\([0-9]*\)\].*/\1/p' \
                "$run_dir/preserved-smoke.txt" | paste -sd, -)"
        fi
        # T6-K: the STRICT companion score. Five checks assert a 404, and an endpoint that does
        # not exist 404s everything — so those points can be collected for absent code. `smoke`
        # above keeps its meaning so the ledger stays readable (the T6-A precedent); this is the
        # second number, and the two belong together. Emitted only when a per-check sheet exists,
        # absent rather than zero otherwise.
        #
        # The denominator is THE SHEET'S OWN, reported by smoke_strict.py rather than written
        # here. It used to be the literal 23 — firestarter's size — for every target, so a CLI
        # run that passed 19 of 19 was recorded "19/23" and a 12-check run "12/23". Any consumer
        # dividing by that literal ranked perfect runs on smaller targets at 83% and 52% and
        # filed them mid-table; one did, and it manufactured the only significant result in a
        # survivability analysis (permutation p 0.011 -> 0.326 once corrected).
        if [ -s "$run_dir/preserved-smoke.txt" ] || [ -s "$run_dir/artifact-smoke.txt" ]; then
            # One line per TREE. `smoke` scores the final files and `smoke_preserved` the best
            # saved copy, so a single strict number beside both is ambiguous — the first wiring
            # read as "4 points withheld" on a run where nothing was withheld and the two numbers
            # simply described different artifacts.
            python3 "$REPO/scripts/smoke_strict.py" --json "$run_dir" 2>/dev/null \
                | python3 -c 'import json,sys
try:
    d=json.load(sys.stdin)
    r=next(iter(d.values()))
    for label,field in (("artifact","smoke_strict"),("preserved","smoke_preserved_strict")):
        if label in r:
            e=r[label]
            print("%s=%d/%d discounted=%s" % (field, e["smoke_strict"], e["total"],
                                              ",".join(map(str, e["discounted"])) or "none"))
except Exception:
    pass' 2>/dev/null
        fi
        echo "merges=$(grep -c 'mutation_merged' "$run_dir/behaviour.ndjson" 2>/dev/null)"
        echo "grounding_stamps=$(grep -c 'criteria-grounding: goal' "$run_dir/autobuilder.log" 2>/dev/null)"
        echo "noDiff_refusals=$(grep -c 'verified-criteria-unmet' "$run_dir/autobuilder.log" 2>/dev/null)"
        echo "t2dr_reopens=$(grep -c 'reopened for rework' "$run_dir/autobuilder.log" 2>/dev/null)"
        echo "positive_facts=$(grep -c 'WITH a status mapping in place' "$run_dir/autobuilder.log" 2>/dev/null)"
        echo "quarantine=$(grep -c 'T4-BN-3: quarantined' "$run_dir/autobuilder.log" 2>/dev/null)"
        # Verification cadence. Every execution-based check (package, boot, T4-CU criterion
        # probes) hangs off autoCompleteRootIfSatisfied, which early-returns while any subgoal is
        # ACTIVE — so a run can build for an hour with nothing but a compile probe looking at it.
        # Recorded per run so "do more closure attempts mean a better score?" is a question the
        # ledger can answer, rather than one asserted from three runs.
        echo "closure_attempts=$(grep -c 'root closure blocked' "$run_dir/autobuilder.log" 2>/dev/null)"
        echo "package_gate_runs=$(grep -c 'package gate result' "$run_dir/autobuilder.log" 2>/dev/null)"
        echo "boot_gate_runs=$(grep -c 'boot gate result' "$run_dir/autobuilder.log" 2>/dev/null)"
        # Counts probing on EITHER target shape. It used to grep only the serving path's
        # marker ('T4-CU: behavioural criteria probed='), which the command path never emits —
        # so it read 0 on run 2026-09-10_12-33-26 while 8 boot-gate runs probed and 3 closures
        # were refuted, and 7-8 on firestarter runs doing less. A ledger field whose meaning
        # silently differs per target is the same defect as the smoke denominator.
        echo "criterion_probe_runs=$(grep -cE '(behavioural|exit-status) criteria probed=' "$run_dir/autobuilder.log" 2>/dev/null)"
        # T6-J: where the run's wall-clock went. Before this, LLM calls and builds together
        # explained under a quarter of a run's minutes and the gates that package and boot the
        # artifact were untimed, so 70 of 89 minutes had no owner. Last readout wins — it is
        # cumulative over the session.
        echo "cost_readout=$(sed -n 's/.*T6-J: session cost — \(.*\)$/\1/p' "$run_dir/autobuilder.log" 2>/dev/null | tail -1)"
        # T2-EX: how much of this run was verifiable AT ALL. Across three frozen runs of one build
        # and one seed the executable share was 71%, 31% and 74% — the run at 31% was dark on
        # verification for its whole length and nothing recorded it. Taken from the LAST reported
        # figure, which is the plan the run ended with. Six runs of this decide whether authoring
        # quality is a cause or a symptom; nothing steers on it before then.
        # sed, not `grep -o '[0-9]*'` — the marker "T2-EX" contains a digit, so a bare number
        # pattern picks the 2 out of the label before it ever reaches the count.
        # T2-EX. `criteria_executable` captured the PERCENT while `criteria_authored` captured a
        # COUNT, under names that read as a matching pair — so "55/11" looked like a ratio of 500%
        # rather than "55%, of 11 authored". It misled its own author on 2026-08-04 within a minute
        # of being read. Both are emitted under unambiguous names now; the old field keeps its
        # historical meaning on existing rows rather than being silently redefined.
        # Accepts both wordings: the phrase moved from "name an endpoint" to "address the
        # surface" when T4-DK made the count answer for targets that do not serve HTTP, and a
        # re-analysis of an older run_dir must still extract rather than silently yield empty.
        echo "criteria_executable_pct=$(sed -n 's/.*criteria executability — [0-9]* authored, [0-9]* \(name an endpoint\|address the surface\), [0-9]* executable (\([0-9]*\)%).*/\2/p' "$run_dir/autobuilder.log" 2>/dev/null | tail -1)"
        echo "criteria_executable_count=$(sed -n 's/.*criteria executability — [0-9]* authored, [0-9]* \(name an endpoint\|address the surface\), \([0-9]*\) executable.*/\2/p' "$run_dir/autobuilder.log" 2>/dev/null | tail -1)"
        echo "criteria_authored=$(sed -n 's/.*criteria executability — \([0-9]*\) authored.*/\1/p' "$run_dir/autobuilder.log" 2>/dev/null | tail -1)"
        # T1-FW: criteria that parse but name an input component nothing can ground. Emitted so the
        # 2026-09-08 change to `criteria_executable_*` stays RECONSTRUCTIBLE rather than a silent
        # step in the ledger: before that date those criteria were counted as executable, so the
        # comparable older figure is this count added back to the new one. The metric was wrong,
        # not redefined -- the probe path always abstained on them -- but a reader comparing rows
        # across the boundary needs the addend, not an assurance.
        echo "criteria_ungroundable_input=$(sed -n 's/.*criteria executability — .* \([0-9]*\) name an input nothing can ground.*/\1/p' "$run_dir/autobuilder.log" 2>/dev/null | tail -1)"
        # T3-CC: the elaboration addend. criteria_executable_pct keeps every declared
        # criterion in its denominator on purpose -- it already changed meaning on
        # 2026-09-08 and moving it twice leaves no comparable window -- so the
        # specification-only share is reconstructible as
        # criteria_executable_count / (criteria_authored - criteria_elaboration).
        echo "criteria_elaboration=$(sed -n 's/.*criteria executability — .* \([0-9]*\) are elaboration beyond.*/\1/p' "$run_dir/autobuilder.log" | tail -1)"
        # T4-DD: the exit-status channel, reported SEPARATELY rather than folded into the fields
        # above. Those measure "how many criteria name an ENDPOINT", which is the web target's
        # question and the basis of every comparison in the 79-run ledger — redefining them would
        # silently change what past rows mean. Reporting zero while ten criteria were probed is how
        # a working channel gets called dead (observed on run 2026-08-26_14-53-24), so it gets its
        # own columns instead. Absent on a target with no command surface, which is correct: the
        # channel abstained, it did not fail.
        echo "exit_status_probe_runs=$(grep -c 'T4-DD: exit-status criteria' "$run_dir/autobuilder.log" 2>/dev/null)"
        echo "exit_status_probed=$(sed -n 's/.*exit-status criteria probed=\([0-9]*\).*/\1/p' "$run_dir/autobuilder.log" 2>/dev/null | tail -1)"
        echo "exit_status_contradicted=$(sed -n 's/.*exit-status criteria .*contradicted=\([0-9]*\).*/\1/p' "$run_dir/autobuilder.log" 2>/dev/null | tail -1)"
        # T2-EY: how much of the run was the loop re-proposing what it had already been refused,
        # and how much of that the gate stopped before an evaluator call. Both, never just the
        # second: recording only what was saved would let the exposure vanish from the record.
        # sed rather than `grep -o '[0-9]*'` — the marker "T2-EY" contains a digit.
        echo "repeat_proposals=$(sed -n 's/.*repeat proposals — [0-9]* distinct rejected, \([0-9]*\) re-proposed.*/\1/p' "$run_dir/autobuilder.log" 2>/dev/null | tail -1)"
        echo "repeats_refused=$(sed -n 's/.*repeat proposals — .* \([0-9]*\) refused before evaluation.*/\1/p' "$run_dir/autobuilder.log" 2>/dev/null | tail -1)"
        # T2-EZ: how much deterministic compile-fix work the injector produced on a red build and
        # how much of it the tree kept, alongside how many fixes it still had to re-derive across
        # cycles. The third number is the one that says whether preservation is working: kept
        # rising while re-derived holds steady would mean the preserved files are not the ones
        # being re-derived. sed rather than a bare number pattern — "T2-EZ" contains a digit.
        echo "injector_files_created=$(sed -n 's/.*injector files — \([0-9]*\) created on a red build.*/\1/p' "$run_dir/autobuilder.log" 2>/dev/null | tail -1)"
        echo "injector_files_kept=$(sed -n 's/.*injector files — [0-9]* created on a red build, \([0-9]*\) kept.*/\1/p' "$run_dir/autobuilder.log" 2>/dev/null | tail -1)"
        echo "injector_fixes_rederived=$(sed -n 's/.*injector files — .* \([0-9]*\) fix(es) re-derived across cycles.*/\1/p' "$run_dir/autobuilder.log" 2>/dev/null | tail -1)"
        # T4-DA: how many of the specification clauses that NO run of the df2a907 frozen series
        # ever articulated this run's plan does articulate. Baseline is 0 per run, verified across
        # all three controls. Scored here so the watch's three-run question accumulates by itself;
        # a run whose plan cannot be read simply reports nothing.
        echo "clauses_closed_vs_control=$(python3 "$REPO/scripts/clause_coverage.py" --against-control \
            "$REPO/scripts/clause_control_df2a907.txt" "$run_dir" 2>/dev/null \
            | sed -n 's/.*closed \([0-9]*\) of [0-9]* control clauses.*/\1/p' | tail -1)"
        echo "median_cycle_seconds=$(python3 - "$run_dir/behaviour.ndjson" <<'PYCYC' 2>/dev/null
import json, sys, datetime as dt
try:
    txt = open(sys.argv[1], errors="replace").read()
except OSError:
    raise SystemExit
dec, i, ts = json.JSONDecoder(), 0, []
while i < len(txt):
    while i < len(txt) and txt[i].isspace():
        i += 1
    if i >= len(txt):
        break
    try:
        o, i = dec.raw_decode(txt, i)
    except ValueError:
        break
    if o.get("event") == "cycle_start":
        ts.append(dt.datetime.fromisoformat(o["timestamp"]))
if len(ts) > 1:
    d = sorted((ts[k + 1] - ts[k]).total_seconds() for k in range(len(ts) - 1))
    print(int(d[len(d) // 2]))
PYCYC
)"
        # T4-DP slice 3: how this run BEGAN, read from the record the run writes itself. Without
        # it a ledger row says how a run ended and nothing about the state it started from, so two
        # rows with the same score are not comparable when one began fresh and one continued.
        python3 - "$target/meta/run-start.json" <<'PYSTART' 2>/dev/null || true
import json, sys
try:
    r = json.load(open(sys.argv[1]))
except Exception:
    raise SystemExit
print("start_mode=" + str(r.get("mode", "")))
print("start_tree=" + str(r.get("situation", "")))
print("start_cleared_tree=" + ("yes" if r.get("treeCleared") else "no"))
PYSTART
        # T6-A drift overview: the final-vs-best delta + where the run peaked + how long it spent
        # drifting after (score_delta > 0 => the run ended worse than a state it already saved).
        python3 "$REPO/scripts/drift_report.py" "$run_dir" \
            --final "$smoke" --preserved "$smoke_preserved" --source "$preserved_source" 2>/dev/null
    } | tee "$run_dir/summary.txt"

    # T6-E: append this run's outcome to the DURABLE ledger in the repo. summary.txt lives in the
    # /tmp run_dir and is lost when /tmp is cleared — which is exactly why outcome ground truth
    # existed for only 14 of 237 recorded runs. The ledger survives, so the scored population
    # grows monotonically. Never gates: exits 0 even if it cannot record.
    python3 "$REPO/scripts/outcome_ledger.py" --append "$run_dir" 2>/dev/null || true

    # T4-CE slice 1: evaluate the field-watch registry against this run_dir. One result line per
    # registered watch (scripts/watches.json is the single home for watch definitions) — sessions
    # read watch_report.txt instead of hand-running greps. Best-effort, never gates the run.
    python3 "$REPO/scripts/watch_report.py" "$run_dir" 2>&1 | tee "$run_dir/watch_report.txt" | sed 's/^/[preflight] /' || true

    # T6-V: the propose step (T4-FC) on this run, now that the yardstick has scored it. Autobuilder drafts what its
    # OWN code should change from the run, checks each draft by reading the run and records it in the target's
    # meta/decisions.ndjson (reviewed later by a Claude session, M-H). The yardstick result is the drafter's most
    # important input, which the loop never sees: the summary's terminal= and smoke= lines plus the per-check
    # sheet. Offline, from this run's jar, with its own log (never the run's). Capped; never fails the run.
    # PREFLIGHT_PROPOSE=0 skips it.
    if [ "${PREFLIGHT_PROPOSE:-1}" != "0" ]; then
        {
            grep -E '^(terminal|smoke)=' "$run_dir/summary.txt"
            [ -s "$run_dir/preserved-smoke.txt" ] && cat "$run_dir/preserved-smoke.txt"
        } > "$target/meta/yardstick-result.txt" 2>/dev/null
        say "T6-V: proposing from this run (drafts for Autobuilder's own code, checked and recorded)"
        timeout 1800 java -Dautobuilder.log.root="$run_dir/propose-logs" \
            -Dloader.main=com.walpro.autobuilder.core.propose.ProposeCommand \
            -cp "$jar" org.springframework.boot.loader.launch.PropertiesLauncher "$target" \
            --spring.profiles.active=dev-auto,fast \
            --autobuilder.propose.roadmap="$REPO/.claude-memory/roadmap.md" \
            --autobuilder.propose.archive="$stamp" \
            > "$run_dir/propose.log" 2>&1 || true
        if grep -q '^PROPOSE:' "$run_dir/propose.log" 2>/dev/null; then
            grep '^PROPOSE:' "$run_dir/propose.log" | sed 's/^/[preflight] /'
        else
            say "T6-V: the propose step left no result line (see $run_dir/propose.log)"
        fi
        cp "$target/meta/decisions.ndjson" "$run_dir/" 2>/dev/null
        cp "$target/meta/propose/digest.txt" "$run_dir/propose-digest.txt" 2>/dev/null
        cp "$target/meta/propose/drafter-answer.txt" "$run_dir/propose-drafter-answer.txt" 2>/dev/null
        rm -f "$target/meta/yardstick-result.txt"
    fi

    # T6-N slice 1: archive the analysis-relevant slice of the run_dir OUTSIDE /tmp.
    #
    # run_dirs are 94-135 MB each and live in /tmp, so a reboot takes them: of 72 recorded runs
    # only 5 still had one, which left every per-cycle question (T6-N, T6-M) unanswerable no
    # matter how many runs were made. T6-E already fixed exactly this loss for the outcome
    # ledger; the lesson did not reach the corpora the ledger points AT.
    #
    # Archived slim, not whole: the graph dumps are 80 MB of the 120 and answer nothing offline,
    # while artifact-build.log / artifact-boot.log are a few KB and are the ONLY record of why an
    # artifact would not build or boot once the tree is gone. Gzipped, a run costs ~2 MB.
    # Never gates the run -- an archiving failure must not fail a run that already happened.
    local archive="${PREFLIGHT_ARCHIVE:-$HOME/.autobuilder/run-archive}/$stamp"
    if mkdir -p "$archive" 2>/dev/null; then
        for f in summary.txt target.txt extra_flags.txt watch_report.txt preserved-smoke.txt \
                 artifact-build.log artifact-boot.log \
                 decisions.ndjson propose.log propose-digest.txt propose-drafter-answer.txt; do
            [ -f "$run_dir/$f" ] && cp "$run_dir/$f" "$archive/" 2>/dev/null
        done
        for f in behaviour.ndjson autobuilder.log GoalStack.json; do
            [ -f "$run_dir/$f" ] && gzip -c "$run_dir/$f" > "$archive/$f.gz" 2>/dev/null
        done
        # The code the run wrote, as sources (build output excluded, a few KB): the only copy that
        # outlives the next run of this target and a reboot. A loop-built solution waiting for the
        # operator's port review is read from here (process/ports/), never from data/<target>/output,
        # which the next run replaces. Before 2026-09-27 such trees survived only when a session
        # moved them aside by hand.
        for tree in artifact preserved-artifact; do
            [ -d "$run_dir/$tree" ] && tar czf "$archive/$tree-src.tar.gz" -C "$run_dir/$tree" \
                --exclude=./target --exclude=./.git --exclude=./node_modules . 2>/dev/null
        done
        [ -f "$target/meta/stuck-ledger.json" ] && cp "$target/meta/stuck-ledger.json" "$archive/" 2>/dev/null
        say "archived run to $archive ($(du -sh "$archive" 2>/dev/null | cut -f1))"
    else
        say "WARNING: could not create $archive — this run's corpus stays in /tmp only"
    fi

    case "$terminal" in
        GOAL_FULFILLED) pass_out "(terminal=GOAL_FULFILLED smoke=$smoke smoke_preserved=$smoke_preserved run=$run_dir)";;
        GOAL_EXHAUSTED|PAUSED|deadline|objective-met|honest-halt*|operator-stop)
            # Honest terminals are DATA, not failures — the driver reports them for analysis.
            pass_out "(terminal=$terminal smoke=$smoke smoke_preserved=$smoke_preserved run=$run_dir — run completed for analysis)";;
        model-unavailable)
            FAILURES+=("terminal=model-unavailable (local model unreachable through 3+ breaker cooldowns — check ollama, not the framework) run=$run_dir"); fail_out;;
        *) FAILURES+=("terminal=$terminal run=$run_dir"); fail_out;;
    esac
}

case "$MODE" in
    quick) run_quick;;
    full)  run_full;;
    live)  run_live "$@";;
    *) echo "usage: $0 quick|full|live [minutes]"; exit 2;;
esac
