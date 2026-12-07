#!/usr/bin/env bash
# A load run on this machine: a fresh release server and a room of chatting bots, with a live line each
# second. Join from another terminal with the command it prints. At the end, or on Ctrl-C, the bots leave,
# the server stops, and build/reports/load/<time>/report.html shows the run in charts.
#
# usage: scripts/load.sh [options]: the generator's own options, which build/bin/native/loadReleaseExecutable/load.kexe
# --help lists with their defaults; the script fills in --nodes, --host-key and --report-dir itself.
# The port is SSHC_LOAD_PORT, by default 22222. SSHC_LOAD_NODES=3 runs a cluster of three nodes instead of one server,
# on that port and the two after it, with the bots going round them; each node's Raft log is in the run's folder, and
# iostat watches the disk that holds it, so that the report shows the writes of the disk. The nodes are started, and
# with SSHC_LOAD_FAULTS=<plan> (all-cases, leader-kill) hurt while the bots chat, by the fault program
# (build/bin/native/faultsReleaseExecutable/faults.kexe --help); SSHC_LOAD_SNAPSHOT_EVERY and SSHC_LOAD_SNAPSHOT_KEEP
# give the nodes' snapshot settings. Exits with the generator's result: 0 if the run was clean.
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
FAULTS=build/bin/native/faultsReleaseExecutable/faults.kexe
# Kept between runs, so that the fingerprint a person accepted in OpenSSH stays valid.
HOST_KEY=build/load/hostkey
STARTUP_WAIT_TENTHS=100

echo "==> building the release binaries"
if [ -n "${SSHC_SERVER_BINARY:-}" ]; then
  ./gradlew --console=plain -q linkLoadReleaseExecutableNative linkFaultsReleaseExecutableNative || exit 1
else
  ./gradlew --console=plain -q linkReleaseExecutableNative linkLoadReleaseExecutableNative linkFaultsReleaseExecutableNative || exit 1
fi

NODES="${SSHC_LOAD_NODES:-1}"
case "$NODES" in ''|*[!0-9]*|0) echo "SSHC_LOAD_NODES must be a number above 0" >&2; exit 2 ;; esac

max_connections="$("$GENERATOR" max-connections "$@")" || exit 2

mkdir -p "$(dirname "$HOST_KEY")"
if [ ! -f "$HOST_KEY" ]; then ssh-keygen -q -t ed25519 -N '' -f "$HOST_KEY" || exit 1; fi
report="build/reports/load/$(date +%Y%m%d-%H%M%S)"
mkdir -p "$report"
cp scripts/load-report.html "$report/report.html"

faults_pid=""
iostat_pid=""
# Stops only what this script started; the fault program stops its nodes.
cleanup() {
  for pid in $faults_pid $iostat_pid; do kill "$pid" 2>/dev/null; done
}
trap cleanup EXIT

# The fault program and its nodes run in a session of their own, so that Ctrl-C reaches only the generator, which then
# lets the bots leave first.
generator_command=()
if [ -n "${SSHC_GENERATOR_CPUS:-}" ]; then generator_command+=(taskset -c "$SSHC_GENERATOR_CPUS"); fi

# Starts the fault program, which starts the nodes, and waits until it prints that they listen: sets nodes_option.
start_nodes() {
  local options=(--server "$SERVER" --nodes "$NODES" --port "$PORT" --host-key "$HOST_KEY" --max-connections "$max_connections"
    --report-dir "$report")
  if [ -n "${SSHC_LOAD_FAULTS:-}" ]; then options+=(--plan "$SSHC_LOAD_FAULTS"); fi
  if [ -n "${SSHC_LOAD_SNAPSHOT_EVERY:-}" ]; then options+=(--snapshot-every "$SSHC_LOAD_SNAPSHOT_EVERY"); fi
  if [ -n "${SSHC_LOAD_SNAPSHOT_KEEP:-}" ]; then options+=(--snapshot-keep "$SSHC_LOAD_SNAPSHOT_KEEP"); fi
  if [ -n "${SSHC_SERVER_CPUS:-}" ]; then options+=(--cpus "$SSHC_SERVER_CPUS"); fi
  setsid "$FAULTS" "${options[@]}" >"$report/faults.log" 2>&1 &
  faults_pid=$!
  local tenths line
  for ((tenths = 0; tenths < STARTUP_WAIT_TENTHS * NODES; tenths++)); do
    line="$(grep -m1 '^ready ' "$report/faults.log")" && { nodes_option="${line#ready }"; return 0; }
    kill -0 "$faults_pid" 2>/dev/null || { echo "the nodes didn't start:" >&2; cat "$report/faults.log" >&2; return 1; }
    sleep 0.1
  done
  echo "the nodes aren't listening yet, giving up" >&2
  return 1
}

# Has iostat watch the disk that holds the report folder, where the Raft logs are: sets iostat_options for the generator.
iostat_options=()
start_iostat() {
  command -v iostat >/dev/null || { echo "iostat isn't installed: the disk isn't watched" >&2; return; }
  local source device
  source="$(findmnt -n -o SOURCE -T "$report")" || { echo "the disk of $report isn't known: it isn't watched" >&2; return; }
  device="$(basename "$(readlink -f "${source%%\[*}")")" # a subvolume of btrfs is written after the device in brackets
  LC_ALL=C setsid iostat -x -d -p "$device" 1 >"$report/iostat.txt" 2>/dev/null &
  iostat_pid=$!
  iostat_options=(--iostat-file "$report/iostat.txt" --device "$device")
}

nodes_option=""
start_nodes || exit 1
if [ "$NODES" -gt 1 ]; then start_iostat; fi

echo
echo "join from another terminal:   ssh -T -p $PORT <your name>@127.0.0.1"
echo "the server's key fingerprint: $(ssh-keygen -lf "$HOST_KEY.pub" | cut -d' ' -f2)"
echo "stop early: Ctrl-C here"
echo

trap ':' INT # the generator handles Ctrl-C itself; the script carries on with the shutdown after it
"${generator_command[@]}" "$GENERATOR" --nodes "$nodes_option" --host-key "$HOST_KEY.pub" --report-dir "$report" \
  "${iostat_options[@]}" "$@"
result=$?

kill -TERM "$faults_pid" 2>/dev/null
wait "$faults_pid" 2>/dev/null
faults_pid=
if [ -n "$iostat_pid" ]; then kill "$iostat_pid" 2>/dev/null; wait "$iostat_pid" 2>/dev/null; iostat_pid=""; fi

echo
echo "==> report: file://$PWD/$report/report.html"
exit "$result"
