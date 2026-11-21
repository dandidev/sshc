#!/usr/bin/env bash
# A load run on this machine: a fresh release server and a room of chatting bots, with a live line each
# second. Join from another terminal with the command it prints. At the end, or on Ctrl-C, the bots leave,
# the server stops, and build/reports/load/<time>/report.html shows the run in charts.
#
# usage: scripts/load.sh [--scenario chat] [--max-present 150] [--users 20] [--duration 20m] [--join-window 2m] [--min-gap 1s] [--max-gap 5s] [--seed 1] [--private-share 0] [--notes 0] [--settle-before 2m] [--settle-after 2m] [--stay infinite] [--away 30s] [--abrupt 0]
# The port is SSHC_LOAD_PORT, by default 22222. Exits with the generator's result: 0 if the run was clean.
# SSHC_SERVER_BINARY: a server built earlier, to run instead of building one. SSHC_SERVER_CPUS and
# SSHC_GENERATOR_CPUS: the CPUs (as `taskset -c` takes them, such as 0 or 1-3) to keep the server and the bots on,
# so that the bots don't take the server's CPU.
set -uo pipefail

cd "$(git rev-parse --show-toplevel)" || exit 1

# Each bot's connection is a file of the generator and of the server, and the soft limit can be as low as 1024 (it is
# under systemd-inhibit), which a run of a thousand bots passes. The processes started below inherit the raised one.
ulimit -n "$(ulimit -Hn)" 2>/dev/null || echo "warning: could not raise the limit of open files" >&2

PORT="${SSHC_LOAD_PORT:-22222}"
SERVER="${SSHC_SERVER_BINARY:-build/bin/native/releaseExecutable/sshc.kexe}"
GENERATOR=build/bin/native/loadReleaseExecutable/load.kexe
# Kept between runs, so that the fingerprint a person accepted in OpenSSH stays valid.
HOST_KEY=build/load/hostkey
STARTUP_WAIT_TENTHS=100

echo "==> building the release binaries"
if [ -n "${SSHC_SERVER_BINARY:-}" ]; then
  ./gradlew --console=plain -q linkLoadReleaseExecutableNative || exit 1
else
  ./gradlew --console=plain -q linkReleaseExecutableNative linkLoadReleaseExecutableNative || exit 1
fi

max_connections="$("$GENERATOR" max-connections "$@")" || exit 2

mkdir -p "$(dirname "$HOST_KEY")"
if [ ! -f "$HOST_KEY" ]; then ssh-keygen -q -t ed25519 -N '' -f "$HOST_KEY" || exit 1; fi
report="build/reports/load/$(date +%Y%m%d-%H%M%S)"
mkdir -p "$report"
cp scripts/load-report.html "$report/report.html"

server_pid=""
# Stops only what this script started.
cleanup() {
  if [ -n "$server_pid" ]; then kill "$server_pid" 2>/dev/null; fi
}
trap cleanup EXIT

# In a session of its own, so that Ctrl-C reaches only the generator, which then lets the bots leave first.
server_command=(setsid)
generator_command=()
if [ -n "${SSHC_SERVER_CPUS:-}" ]; then server_command+=(taskset -c "$SSHC_SERVER_CPUS"); fi
if [ -n "${SSHC_GENERATOR_CPUS:-}" ]; then generator_command+=(taskset -c "$SSHC_GENERATOR_CPUS"); fi
"${server_command[@]}" "$SERVER" "$PORT" "$HOST_KEY" "$max_connections" >"$report/server.log" 2>&1 &
server_pid=$!

for ((tenths = 0; tenths < STARTUP_WAIT_TENTHS; tenths++)); do
  if grep -q "Listening on" "$report/server.log"; then break; fi
  kill -0 "$server_pid" 2>/dev/null || { echo "the server didn't start:" >&2; cat "$report/server.log" >&2; exit 1; }
  sleep 0.1
done
grep -q "Listening on" "$report/server.log" || { echo "the server isn't listening yet, giving up" >&2; exit 1; }

echo
echo "join from another terminal:   ssh -T -p $PORT <your name>@127.0.0.1"
echo "the server's key fingerprint: $(ssh-keygen -lf "$HOST_KEY.pub" | cut -d' ' -f2)"
echo "stop early: Ctrl-C here"
echo

trap ':' INT # the generator handles Ctrl-C itself; the script carries on with the shutdown after it
"${generator_command[@]}" "$GENERATOR" --port "$PORT" --host-key "$HOST_KEY.pub" --report-dir "$report" \
  --server-pid "$server_pid" "$@"
result=$?

kill -TERM "$server_pid" 2>/dev/null
wait "$server_pid" 2>/dev/null
server_pid=""

echo
echo "==> report: file://$PWD/$report/report.html"
exit "$result"
