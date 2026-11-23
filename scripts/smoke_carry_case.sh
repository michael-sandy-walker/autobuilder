#!/bin/bash
# smoke_carry_case.sh -- the yardstick of a carry-through's run (T4-FG, scripts/carry_case.py): what the module's
# seed states, and nothing more. Usage: <artifact-jar> (terminating mode). Last line: SMOKE: <pass>/3.
#   [1] the existing tests of the cut are unmodified (they are the operator's);
#   [2] the loop added at least one test (the seed asks it to show the change by tests it writes);
#   [3] the whole suite of the module passes, run in a copy.
# Whether the TICKET is done is not this script's to say: that is judged after the run, on Autobuilder's whole tree
# at the pinned commit with the run's patch (CarryCommand conclude), where the full suite and the stated check run.
# The case is the tree's own: carry_case.py names the module pom's artifactId after the case.
HERE="$(cd "$(dirname "$0")" && pwd)"
JAR="${1:?usage: smoke_carry_case.sh <artifact-jar>}"
TREE="$(cd "$(dirname "$JAR")/.." && pwd)"
CASE=$(python3 -c "import re,sys; m=re.search(r'<artifactId>([^<]+)</artifactId>', re.sub(r'<parent>.*?</parent>', '', open(sys.argv[1]).read(), flags=re.S)); print(m.group(1) if m else '')" "$TREE/pom.xml" 2>/dev/null)
[ -n "$CASE" ] && [ -f "$HERE/../data/$CASE/bootstrap/carry.json" ] || { echo "smoke_carry_case: no carry case named by $TREE/pom.xml"; echo "SMOKE: 0/3"; exit 0; }
n=0; pass=0
chk(){ n=$((n+1)); if [ "$1" = "$2" ]; then pass=$((pass+1)); echo "PASS [$n] $3"; else echo "FAIL [$n] $3 (want $2 got $1)"; fi; }
SCRATCH=$(mktemp -d)
trap 'rm -rf "$SCRATCH"' EXIT
"$HERE/prepare_module_change.sh" "$CASE" "$SCRATCH/orig" > /dev/null 2>&1
u=untouched
while IFS= read -r f; do
    cmp -s "$SCRATCH/orig/src/test/$f" "$TREE/src/test/$f" || { u=modified; echo "      changed: src/test/$f"; }
done < <(cd "$SCRATCH/orig/src/test" 2>/dev/null && find . -type f | sed 's|^\./||' | sort)
chk "$u" untouched "the existing tests are unmodified"
added=$(comm -13 <(cd "$SCRATCH/orig/src/test" 2>/dev/null && find . -name '*.java' | sort) \
                 <(cd "$TREE/src/test" 2>/dev/null && find . -name '*.java' | sort) | wc -l)
[ "$added" -gt 0 ] && a=yes || a=no
chk "$a" yes "the loop added a test ($added new test file(s))"
cp -a "$TREE" "$SCRATCH/p" 2>/dev/null; rm -rf "${SCRATCH:?}/p/target"
(cd "$SCRATCH/p" && timeout 900 mvn -B -q -o test > "$SCRATCH/test.log" 2>&1) && suite=pass || suite=fail
[ "$suite" = pass ] || tail -20 "$SCRATCH/test.log" | sed 's/^/      /'
chk "$suite" pass "the module's whole suite passes"
echo "SMOKE: $pass/$n"
