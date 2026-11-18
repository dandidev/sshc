#!/usr/bin/env bash
# The load runs of both reactor timings (ReactorMode.SCHEDULED and POLLING) at several numbers of bots, one after
# the other on this machine, and a table of the median of each figure over the runs.
#
# Each run has the same chat as scripts/load.sh makes: half of the bots talk privately in pairs, and a share of the
# occasional bots' messages are notes to them. The server is kept on one CPU and the bots on others, so that the bots
# don't take the server's CPU, and the server's own CPU shows when it is full. The two timings take turns in each
# round, so that a slow minute on the machine doesn't fall on one of them only. Don't run anything heavy meanwhile.
#
# usage: scripts/load-matrix.sh [--users "10 50 100 200"] [--runs 3] [--duration 5m] [--join-window 1m]
#                               [--user-interval 30] [--private-share 0.5] [--notes 0.3]
#   --user-interval: seconds between the messages of one bot on average, so the room's rate grows with the bots.
# SSHC_SERVER_CPUS (default 0) and SSHC_GENERATOR_CPUS (default 1-3) say which CPUs the two use, as `taskset -c` takes them.
# The results are in build/load/matrix-<time>/: table.md, and a log and report folder note for each run.
set -uo pipefail

cd "$(git rev-parse --show-toplevel)" || exit 1

users_list="10 50 100 200"
runs=3
duration=5m
join_window=1m
user_interval=30
private_share=0.5
notes=0.3
while [ $# -gt 0 ]; do
  case "$1" in
    --users) users_list="$2" ;;
    --runs) runs="$2" ;;
    --duration) duration="$2" ;;
    --join-window) join_window="$2" ;;
    --user-interval) user_interval="$2" ;;
    --private-share) private_share="$2" ;;
    --notes) notes="$2" ;;
    *) echo "unknown argument $1" >&2; exit 2 ;;
  esac
  shift 2 || { echo "every option needs a value" >&2; exit 2; }
done

MAIN=src/nativeMain/kotlin/Main.kt
BUILT=build/bin/native/releaseExecutable/sshc.kexe
MODES="SCHEDULED POLLING"
# The figures of figures.txt in the table, with their headings.
FIGURES="p50Ms:p50_ms p95Ms:p95_ms p99Ms:p99_ms serverCpuMean:cpu% serverCpuMax:cpu_max% serverThreadCpuMean:reactor% serverWakeupsMean:wake/s serverPreemptionsMean:preempt/s serverRssMibMax:rss_MiB serverOpenFilesMax:files serverThreadsMax:threads"

if ! git diff --quiet -- "$MAIN"; then
  echo "$MAIN has changes: the script changes REACTOR_MODE in it and puts it back; commit or undo them first" >&2
  exit 1
fi

out="build/load/matrix-$(date +%Y%m%d-%H%M%S)"
mkdir -p "$out"
original="$out/Main.kt.original"
cp "$MAIN" "$original"
restore() { cp "$original" "$MAIN"; }
trap restore EXIT

for mode in $MODES; do
  echo "==> building the server with ReactorMode.$mode"
  sed -i "s/^private val REACTOR_MODE = ReactorMode\.[A-Z]*/private val REACTOR_MODE = ReactorMode.$mode/" "$MAIN"
  grep -q "^private val REACTOR_MODE = ReactorMode.$mode" "$MAIN" || { echo "REACTOR_MODE not found in $MAIN" >&2; exit 1; }
  ./gradlew --console=plain -q linkReleaseExecutableNative || exit 1
  cp "$BUILT" "$out/sshc-$mode.kexe"
done
restore
git diff --quiet -- "$MAIN" || { echo "$MAIN is not as it was" >&2; exit 1; }

# One run of $mode with $users bots; the folder of its figures goes to $out/<users>-<mode>-<run>.dir.
run_once() {
  local users="$1" mode="$2" run="$3" name="$1-$2-$3"
  # A pause of 0.4 to 2 times a third of the average: the same spread as the default 1 to 5 s around 3 s.
  local average_ms=$(awk -v seconds="$user_interval" -v users="$users" 'BEGIN { printf "%d", seconds * 1000 / users }')
  local min_ms=$((average_ms * 1 / 3)) max_ms=$((average_ms * 5 / 3))
  [ "$min_ms" -ge 1 ] || min_ms=1
  echo "==> $name: $users bots, $mode, a message every ${min_ms}-${max_ms} ms"
  SSHC_SERVER_BINARY="$out/sshc-$mode.kexe" SSHC_SERVER_CPUS="${SSHC_SERVER_CPUS:-0}" SSHC_GENERATOR_CPUS="${SSHC_GENERATOR_CPUS:-1-3}" \
    ./scripts/load.sh --users "$users" --duration "$duration" --join-window "$join_window" \
    --min-gap "${min_ms}ms" --max-gap "${max_ms}ms" --private-share "$private_share" --notes "$notes" --seed "$run" \
    >"$out/$name.log" 2>&1
  local report
  report="$(sed -n 's|^==> report: file://||p' "$out/$name.log" | tail -1)"
  report="$(dirname "$report")"
  if [ -f "$report/figures.txt" ]; then
    echo "$report" >"$out/$name.dir"
  else
    echo "    no figures: see $out/$name.log" >&2
  fi
}

for users in $users_list; do
  for ((run = 1; run <= runs; run++)); do
    if ((run % 2 == 1)); then order="$MODES"; else order="POLLING SCHEDULED"; fi
    for mode in $order; do run_once "$users" "$mode" "$run"; done
  done
done

# The median of the numbers on the lines it reads (the lower one of two), or a dash if there are none.
median() { sort -g | awk '{ v[NR] = $1 } END { if (NR) printf "%.1f", v[int((NR + 1) / 2)]; else printf "-" }'; }

{
  printf '| users | mode | clean runs |'
  for figure in $FIGURES; do printf ' %s |' "${figure#*:}"; done
  printf '\n|---|---|---|'
  for figure in $FIGURES; do printf '%s' '---|'; done
  printf '\n'
  for users in $users_list; do
    for mode in $MODES; do
      clean=0
      reports=()
      for ((run = 1; run <= runs; run++)); do
        [ -f "$out/$users-$mode-$run.dir" ] || continue
        report="$(cat "$out/$users-$mode-$run.dir")"
        reports+=("$report/figures.txt")
        if [ "$(awk '$1 == "clean" { print $2 }' "$report/figures.txt")" = "1.0" ]; then clean=$((clean + 1)); fi
      done
      printf '| %s | %s | %s/%s |' "$users" "$mode" "$clean" "$runs"
      for figure in $FIGURES; do
        key="${figure%%:*}"
        value="-"
        if [ ${#reports[@]} -gt 0 ]; then value="$(awk -v key="$key" '$1 == key { print $2 }' "${reports[@]}" | median)"; fi
        printf ' %s |' "$value"
      done
      printf '\n'
    done
  done
} | tee "$out/table.md"

echo
echo "==> table: $out/table.md"
