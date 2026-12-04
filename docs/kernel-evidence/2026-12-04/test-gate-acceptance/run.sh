#!/usr/bin/env bash
# T4-KI test-gate run: journal verdicts required; the repair is accepted only by the test gate measured on the staged candidate.
set -euo pipefail
repo="$1"; here="$(cd "$(dirname "$0")" && pwd)"; jar="$here/autobuilder.jar"
suite=$(mktemp -d "$here/run-XXXXXX"); run="$suite/cashbook"
mkdir -p "$run/bootstrap" "$run/output"
cp -R "$repo/data/cashbook/bootstrap/." "$run/bootstrap/"
cp "$run/bootstrap/module/"{pom.xml,README.md} "$run/output/"
cp -R "$run/bootstrap/spec/." "$run/output/"
# Suite-progress acceptance answers only declared 'gate: tests' obligations; without them only the gate can accept the repair.
sed -i '/^gate: tests /d' "$run/bootstrap/seed.obligations.txt"
printf '%s\n' "$run"
container=$(docker run --rm -d -e NEO4J_AUTH=none -p 127.0.0.1::7687 neo4j:5)
app_pid=; proxy_pid=
trap 'if [ -n "$app_pid" ]; then kill "$app_pid" 2>/dev/null || true; wait "$app_pid" 2>/dev/null || true; fi; if [ -n "$proxy_pid" ]; then kill "$proxy_pid" 2>/dev/null || true; fi; docker stop "$container" >/dev/null 2>&1 || true' EXIT
port=$(docker port "$container" 7687/tcp | cut -d: -f2)
for i in {1..45}; do docker exec "$container" cypher-shell -a bolt://localhost:7687 'RETURN 1' >/dev/null 2>&1 && break; sleep 1; done
cd "$run"
python3 "$here/proxy.py" "$run" "$here/fixture" > "$run/proxy.log" 2>&1 & proxy_pid=$!
for ((i=0;i<20;i++)); do [ ! -s "$run/proxy-port" ] || break; sleep 0.25; done
proxy_port=$(cat "$run/proxy-port")
webport=$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1])')
timeout --signal=TERM --kill-after=20s 900s java -Dautobuilder.home.port=0 -jar "$jar" \
  --file.base-path="$run" --server.port="$webport" --server.address=127.0.0.1 --spring.profiles.active=dev-auto,fast \
  --autobuilder.start.mode=ADOPT_PROJECT --autobuilder.run.budget-minutes=14 \
  --autobuilder.kernel.shadow-enabled=true --autobuilder.kernel.project-journal-enabled=true \
  --autobuilder.kernel.require-merge-verdicts=true --autobuilder.kernel.stage-merges=true \
  --autobuilder.build.isolate-deferred-probes=false --autobuilder.propose.at-run-end=false \
  --llm.api.url=http://127.0.0.1:$proxy_port/v1/chat/completions --llm.api.model=qwen3.8 \
  --spring.data.neo4j.uri="bolt://localhost:$port" --spring.data.neo4j.password= \
  --spring.neo4j.uri="bolt://localhost:$port" --spring.neo4j.authentication.password= \
  >"$run/console.log" 2>&1 &
app_pid=$!
for ((i=0;i<60;i++)); do
  kill -0 "$app_pid" 2>/dev/null || break
  if curl --silent --fail --max-time 15 "http://localhost:$webport/autobuilder/start-state" > "$run/start-state.json" \
     && python3 -c 'import json,sys; s=json.load(sys.stdin); sys.exit(0 if s.get("awaitingGoal") is True else 1)' < "$run/start-state.json"; then
    curl --silent --show-error --fail --max-time 60 -X POST -H 'Content-Type: text/plain' \
      --data-binary "@$run/bootstrap/seed.txt" "http://localhost:$webport/autobuilder/goal" > "$run/goal-receipt.json"
    break
  fi
  sleep 2
done
python3 -c 'import json,sys; sys.exit(0 if json.load(sys.stdin).get("ok") is True else 1)' < "$run/goal-receipt.json" || { tail -50 "$run/console.log" >&2; exit 1; }
for ((i=0;i<420;i++)); do
  kill -0 "$app_pid" 2>/dev/null || break
  if python3 - "$run" <<'CHECK'
import json, sys
from pathlib import Path
journal = Path(sys.argv[1]) / 'meta/kernel/project-events.json'
events = json.loads(journal.read_text()) if journal.is_file() else []
sys.exit(0 if sum(e['eventType'] == 'LegacyMergePublished' for e in events) >= 2 else 1)
CHECK
  then echo 'Observed the second journal-recorded publication.'; sleep 12; kill "$app_pid" 2>/dev/null || true; break; fi
  sleep 2
done
wait "$app_pid" || code=$?
app_pid=
python3 "$repo/scripts/kernel_shadow_report.py" "$run/meta/kernel-shadow" > "$run/shadow-report.json" || true
cat "$run/shadow-report.json"
exit "${code:-0}"
