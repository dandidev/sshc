#!/usr/bin/env bash
# A load run with the server's memory measured from the outside: see docs/load-run.md, "Memory".
# usage: scripts/memory/measure.sh <label> "<environment for the server, such as MALLOC_ARENA_MAX=1>" <scripts/load.sh arguments>
# The server runs with a small LD_PRELOAD library (mstat.c) that prints glibc's malloc figures on SIGUSR1 and trims on SIGUSR2.
# Every 20 s the script reads /proc/<server>/status and asks for the figures; in each valley (no bot present for 45 s) it
# also writes the mappings, trims, and reads again. Everything goes to build/memory/<label>/: load.log, samples.log,
# smaps-*.txt, and the report's server.log (which holds the MSTAT lines), figures.txt and data.js.
# TRIM_EVERY=<seconds> also trims that often while bots are present, to see what the floor is at that crowd (off by default).
# The server should be the only process whose name starts with sshclub-standal (the kernel keeps 15 characters of a name): the script finds it by that.
set -uo pipefail
cd "$(git rev-parse --show-toplevel)" || exit 1
LABEL=${1:?label}; EXTRA=${2-}; shift 2
OUT=build/memory/$LABEL; rm -rf "$OUT"; mkdir -p "$OUT"
LOG=$OUT/load.log; DONE=$OUT/done

gcc -shared -fPIC -O1 -o build/memory/libmstat.so scripts/memory/mstat.c -lpthread || exit 1
cat > build/memory/server-wrapped.sh <<W
#!/usr/bin/env bash
exec env LD_PRELOAD=$PWD/build/memory/libmstat.so \${SSHC_EXTRA_ENV:-} $PWD/build/bin/native/standaloneReleaseExecutable/sshclub-standalone.kexe "\$@"
W
chmod +x build/memory/server-wrapped.sh

# The anonymous mappings of the server that hold most, and the totals: where its memory sits.
dump() {
  awk '/^[0-9a-f]+-[0-9a-f]+ /{name=$6; range=$1; perms=$2} /^Size:/{size=$2} /^Rss:/{if ($2>=256) print $2" KiB rss of "size" KiB  "perms" "range" "name}' "/proc/$1/smaps" | sort -rn | head -25 > "$2"
  grep -E '^(Rss|Pss_Anon|Pss_File|Anonymous)' "/proc/$1/smaps_rollup" >> "$2"
}
sample() {
  local pid=$1 tag=$2 status="/proc/$1/status"
  echo "$(date +%s) $tag bots=$(grep -E '^[0-9]+:[0-9]+ ' "$LOG" | tail -1 | awk '{print $2}') rss_kib=$(awk '/VmRSS/{print $2}' "$status") anon_kib=$(awk '/RssAnon/{print $2}' "$status") file_kib=$(awk '/RssFile/{print $2}' "$status") threads=$(awk '/Threads/{print $2}' "$status")" >> "$OUT/samples.log"
}
watch_memory() {
  local seen=0 zero_since=0 trimmed=0 valley=0 pid bots now last_trim periodic_trims=0
  last_trim=$(date +%s)
  while [ ! -f "$DONE" ]; do
    pid=$(pgrep -x sshclub-standal | head -1)
    if [ -n "$pid" ]; then
      bots=$(grep -E '^[0-9]+:[0-9]+ ' "$LOG" | tail -1 | awk '{print $2}' | cut -d/ -f1)
      kill -USR1 "$pid"; sample "$pid" periodic
      now=$(date +%s)
      if [ -n "$bots" ] && [ "$bots" -gt 0 ] 2>/dev/null; then seen=1; zero_since=0; trimmed=0; fi
      if [ "$bots" = "0" ] && [ $seen = 1 ]; then
        [ $zero_since = 0 ] && zero_since=$now
        if [ $((now - zero_since)) -ge 45 ] && [ $trimmed = 0 ]; then
          valley=$((valley + 1)); trimmed=1
          dump "$pid" "$OUT/smaps-valley$valley-before.txt"; sample "$pid" "valley${valley}_before_trim"
          kill -USR2 "$pid"; sleep 3
          sample "$pid" "valley${valley}_after_trim"; dump "$pid" "$OUT/smaps-valley$valley-after.txt"
        fi
      fi
      if [ "${TRIM_EVERY:-0}" -gt 0 ] && [ -n "$bots" ] && [ "$bots" -gt 0 ] 2>/dev/null && [ $((now - last_trim)) -ge "$TRIM_EVERY" ]; then
        periodic_trims=$((periodic_trims + 1)); last_trim=$now
        dump "$pid" "$OUT/smaps-trim$periodic_trims-before.txt"; sample "$pid" "trim${periodic_trims}_before_trim"
        kill -USR2 "$pid"; sleep 3
        sample "$pid" "trim${periodic_trims}_after_trim"; dump "$pid" "$OUT/smaps-trim$periodic_trims-after.txt"
      fi
      if [ -n "$bots" ] && [ "$bots" -ge "${PEAK_BOTS:-85}" ] 2>/dev/null && [ ! -f "$OUT/smaps-peak.txt" ]; then dump "$pid" "$OUT/smaps-peak.txt"; fi
    fi
    sleep 20
  done
}
watch_memory &
export SSHC_SERVER_BINARY=$PWD/build/memory/server-wrapped.sh SSHC_EXTRA_ENV="$EXTRA"
./scripts/load.sh "$@" > "$LOG" 2>&1
echo $? > "$DONE"
D=$(ls -td build/reports/load/*/ | head -1)
cp "$D/server.log" "$D/figures.txt" "$D/data.js" "$OUT/"
