#!/usr/bin/env bash
# A load run on this machine: a fresh release server and a room of chatting bots, with a live line each
# second. Join from another terminal with the command it prints. At the end, or on Ctrl-C, the bots leave,
# the server stops, and build/reports/load/<time>/report.html shows the run in charts.
#
# usage: scripts/load.sh [options]: the generator's own options, which build/bin/native/loadReleaseExecutable/load.kexe
# --help lists with their defaults; the script fills in --nodes, --host-key and --report-dir itself.
# The port is SSHC_LOAD_PORT, by default 22222. SSHC_LOAD_NODES=3 runs a cluster of three nodes instead of one server,
# on that port and the two after it, with the bots going round them; each node's Raft log is in the run's folder, and
# iostat watches the disk that holds it, so that the report shows the writes of the disk. Exits with the generator's
# result: 0 if the run was clean.
# SSHC_SERVER_BINARY: a server built earlier, to run instead of building one. SSHC_SERVER_CPUS and
# SSHC_GENERATOR_CPUS: the CPUs (as `taskset -c` takes them, such as 0 or 1-3) to keep the server and the bots on,
# so that the bots don't take the server's CPU.
set -uo pipefail

cd "$(git rev-parse --show-toplevel)" || exit 1

# Each bot's connection is a file of the generator and of the server, and the soft limit can be as low as 1024 (it is
# under systemd-inhibit), which a run of a thousand bots passes. The processes started below inherit the raised one.
ulimit -n "$(ulimit -Hn)" 2>/dev/null || echo "warning: could not raise the limit of open files" >&2

PORT="${SSHC_LOAD_PORT:-22222}"
NODES="${SSHC_LOAD_NODES:-1}"
case "$NODES" in ''|*[!0-9]*|0) echo "SSHC_LOAD_NODES must be a number above 0" >&2; exit 2 ;; esac
# One server is the standalone program; more are nodes of a cluster.
if [ "$NODES" -gt 1 ]; then
  PROGRAM=node
else
  PROGRAM=standalone
fi
SERVER="${SSHC_SERVER_BINARY:-build/bin/native/${PROGRAM}ReleaseExecutable/sshclub-$PROGRAM.kexe}"
GENERATOR=build/bin/native/loadReleaseExecutable/load.kexe
# Kept between runs, so that the fingerprint a person accepted in OpenSSH stays valid.
HOST_KEY=build/load/hostkey
STARTUP_WAIT_TENTHS=100

echo "==> building the release binaries"
if [ -n "${SSHC_SERVER_BINARY:-}" ]; then
  ./gradlew --console=plain -q linkLoadReleaseExecutableNative || exit 1
else
  ./gradlew --console=plain -q "link${PROGRAM^}ReleaseExecutableNative" linkLoadReleaseExecutableNative || exit 1
fi

LINK_PORT_OFFSET=100 # a node's link port is its SSH port and this
KEY_BYTES=32

max_connections="$("$GENERATOR" max-connections "$@")" || exit 2

mkdir -p "$(dirname "$HOST_KEY")"
if [ ! -f "$HOST_KEY" ]; then ssh-keygen -q -t ed25519 -N '' -f "$HOST_KEY" || exit 1; fi
report="build/reports/load/$(date +%Y%m%d-%H%M%S)"
mkdir -p "$report"
cp scripts/load-report.html "$report/report.html"

server_pids=()
iostat_pid=""
# Stops only what this script started.
cleanup() {
  for pid in "${server_pids[@]}" $iostat_pid; do kill "$pid" 2>/dev/null; done
}
trap cleanup EXIT

# In a session of its own, so that Ctrl-C reaches only the generator, which then lets the bots leave first.
server_command=(setsid)
generator_command=()
if [ -n "${SSHC_SERVER_CPUS:-}" ]; then server_command+=(taskset -c "$SSHC_SERVER_CPUS"); fi
if [ -n "${SSHC_GENERATOR_CPUS:-}" ]; then generator_command+=(taskset -c "$SSHC_GENERATOR_CPUS"); fi

# Returns the log of node $1: the only server's, when there is one node.
log_of() {
  if [ "$NODES" -gt 1 ]; then echo "$report/node$1.log"; else echo "$report/server.log"; fi
}

# Writes the cluster config, the same for every node: the link port of each.
write_cluster_config() {
  local node
  for ((node = 1; node <= NODES; node++)); do
    echo "node.$node=127.0.0.1:$((PORT + LINK_PORT_OFFSET + node - 1))"
  done >"$report/cluster.conf"
}

# Writes the node config of node $1.
write_node_config() {
  local node=$1
  {
    echo "node=$node"
    echo "key-file=$PWD/$report/cluster.key"
    echo "log-dir=$PWD/$report/raft$node"
  } >"$report/node$node.conf"
}

# Starts node $1 and adds its process to server_pids.
start_node() {
  local node=$1 config=()
  if [ "$NODES" -gt 1 ]; then
    write_node_config "$node"
    config=(--cluster-config "$report/cluster.conf" --node-config "$report/node$node.conf")
  fi
  "${server_command[@]}" "$SERVER" "$((PORT + node - 1))" "$HOST_KEY" "$max_connections" "${config[@]}" >"$(log_of "$node")" 2>&1 &
  server_pids+=("$!")
}

# Waits until the log $2 of the server with the process $1 says it is listening.
await_listening() {
  local pid=$1 log=$2 tenths
  for ((tenths = 0; tenths < STARTUP_WAIT_TENTHS; tenths++)); do
    if grep -q "listening on" "$log"; then return 0; fi
    kill -0 "$pid" 2>/dev/null || { echo "the server didn't start:" >&2; cat "$log" >&2; return 1; }
    sleep 0.1
  done
  echo "the server isn't listening yet, giving up" >&2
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

if [ "$NODES" -gt 1 ]; then
  head -c "$KEY_BYTES" /dev/urandom >"$report/cluster.key" || exit 1
  write_cluster_config
fi
nodes_option=""
for ((node = 1; node <= NODES; node++)); do
  start_node "$node"
  await_listening "${server_pids[node - 1]}" "$(log_of "$node")" || exit 1
  nodes_option+="${nodes_option:+,}$((PORT + node - 1)):${server_pids[node - 1]}"
done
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

for pid in "${server_pids[@]}"; do kill -TERM "$pid" 2>/dev/null; done
for pid in "${server_pids[@]}"; do wait "$pid" 2>/dev/null; done
server_pids=()
if [ -n "$iostat_pid" ]; then kill "$iostat_pid" 2>/dev/null; wait "$iostat_pid" 2>/dev/null; iostat_pid=""; fi

echo
echo "==> report: file://$PWD/$report/report.html"
exit "$result"
