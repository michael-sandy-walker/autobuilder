#!/usr/bin/env bash
# T4-KI restart run: stop the JVM (SIGKILL) after the journal accepts Entry and before the merge publishes it,
# restart the same project with CONTINUE_LINEAGE, and watch the carried candidate merge from the journal alone.
set -euo pipefail
repo="$1"; here="$(cd "$(dirname "$0")" && pwd)"; jar="$here/autobuilder.jar"
suite=$(mktemp -d "$here/run-XXXXXX"); run="$suite/cashbook"
mkdir -p "$run/bootstrap" "$run/output"
cp -R "$repo/data/cashbook/bootstrap/." "$run/bootstrap/"
cp "$run/bootstrap/module/"{pom.xml,README.md} "$run/output/"
cp -R "$run/bootstrap/spec/." "$run/output/"
printf '%s\n' "$run"
container=$(docker run --rm -d -e NEO4J_AUTH=none -p 127.0.0.1::7687 neo4j:5)
app_pid=; proxy_pid=
cleanup() {
  if [ -n "$app_pid" ]; then kill "$app_pid" 2>/dev/null || true; wait "$app_pid" 2>/dev/null || true; fi
  if [ -n "$proxy_pid" ]; then kill "$proxy_pid" 2>/dev/null || true; fi
  docker stop "$container" >/dev/null 2>&1 || true
}
trap cleanup EXIT
port=$(docker port "$container" 7687/tcp | cut -d: -f2)
for i in {1..45}; do docker exec "$container" cypher-shell -a bolt://localhost:7687 'RETURN 1' >/dev/null 2>&1 && break; sleep 1; done
cd "$run"
journal="$run/meta/kernel/project-events.json"
count() { python3 -c 'import json,sys,os; p=sys.argv[1]; ev=json.load(open(p)) if os.path.isfile(p) else []; print(sum(e["eventType"]==sys.argv[2] for e in ev))' "$journal" "$1" 2>/dev/null || echo 0; }

launch() { # phase start-mode
  rm -f "$run/proxy-port-$1"
  python3 "$here/proxy.py" "$run" "$here/fixture" "$1" > "$run/proxy-$1.log" 2>&1 & proxy_pid=$!
  for ((i=0;i<20;i++)); do [ ! -s "$run/proxy-port-$1" ] || break; sleep 0.25; done
  webport=$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1])')
  java -Dautobuilder.home.port=0 -jar "$jar" \
    --file.base-path="$run" --server.port="$webport" --server.address=127.0.0.1 --spring.profiles.active=dev-auto,fast \
    --autobuilder.start.mode="$2" --autobuilder.run.budget-minutes=10 \
    --autobuilder.kernel.shadow-enabled=true --autobuilder.kernel.project-journal-enabled=true \
    --autobuilder.kernel.require-merge-verdicts=true --autobuilder.kernel.stage-merges=true \
    --autobuilder.build.isolate-deferred-probes=false --autobuilder.propose.at-run-end=false \
    --llm.api.url=http://127.0.0.1:$(cat "$run/proxy-port-$1")/v1/chat/completions --llm.api.model=qwen3.8 \
    --spring.data.neo4j.uri="bolt://localhost:$port" --spring.data.neo4j.password= \
    --spring.neo4j.uri="bolt://localhost:$port" --spring.neo4j.authentication.password= \
    >"$run/console-$1.log" 2>&1 &
  app_pid=$!
}

launch 1 ADOPT_PROJECT
for ((i=0;i<60;i++)); do
  kill -0 "$app_pid" 2>/dev/null || break
  if curl --silent --fail --max-time 15 "http://localhost:$webport/autobuilder/start-state" > "$run/start-state.json" \
     && python3 -c 'import json,sys; sys.exit(0 if json.load(sys.stdin).get("awaitingGoal") is True else 1)' < "$run/start-state.json"; then
    curl --silent --show-error --fail --max-time 60 -X POST -H 'Content-Type: text/plain' \
      --data-binary "@$run/bootstrap/seed.txt" "http://localhost:$webport/autobuilder/goal" > "$run/goal-receipt.json"
    break
  fi
  sleep 2
done
# Phase 1: stop the JVM as soon as the journal commits the acceptance, before the merge can publish.
stopped=
for ((i=0;i<3000;i++)); do
  kill -0 "$app_pid" 2>/dev/null || break
  if [ "$(count MutationAccepted)" -ge 1 ]; then
    kill -9 "$app_pid"; stopped=$(date +%s.%N); wait "$app_pid" 2>/dev/null || true; app_pid=
    break
  fi
  sleep 0.1
done
kill "$proxy_pid" 2>/dev/null || true; proxy_pid=
[ -n "$stopped" ] || { echo 'Phase 1 ended without a journal acceptance'; exit 1; }
echo "Stopped after acceptance: accepted=$(count MutationAccepted) published=$(count LegacyMergePublished)"
ls "$run/output/src/main/java/org/cashbook/ledger/Entry.java" 2>/dev/null && echo 'Entry.java already live' || echo 'Entry.java not live'
cp "$journal" "$run/journal-at-stop.json"

# Phase 2: the same project, continued; every new evaluation is rejected.
launch 2 CONTINUE_LINEAGE
for ((i=0;i<300;i++)); do
  kill -0 "$app_pid" 2>/dev/null || break
  if [ "$(count LegacyMergePublished)" -ge 1 ]; then echo 'Observed the carried candidate published.'; sleep 12; break; fi
  sleep 2
done
kill "$app_pid" 2>/dev/null || true; wait "$app_pid" 2>/dev/null || true; app_pid=
echo "After restart: accepted=$(count MutationAccepted) published=$(count LegacyMergePublished)"
