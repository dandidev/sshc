package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.link.NodeLink
import io.github.dandidev.sshc.link.NodeAddress
import io.github.dandidev.sshc.raft.RaftNode
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val PEER_PREFIX = "peer."
private const val COMMENT_MARK = '#'

// libraft's election time is 1 s: a heartbeat must come well within it, and quicker than 10 ms is only load.
private val HEARTBEAT_RANGE = 10.milliseconds..500.milliseconds

// Shorter than 2 s takes a slow node for a dead one; longer than 10 minutes keeps the ghosts of a dead one too long.
private val SILENCE_RANGE = 2.seconds..10.minutes

// Entries: a snapshot more often than every 10 is only work, and a log longer than a million entries only disk.
private val SNAPSHOT_EVERY_RANGE = 10L..1_000_000L
private val SNAPSHOT_KEEP_RANGE = 1L..1_000_000L

/**
 * What a node needs to join a cluster, from the file named on the command line: the node's own [node] number and the
 * address it listens on, the [peers] by number, the [clusterKey] that proves and seals what the nodes send, and the
 * [logDirectory] where its Raft log is kept; how often a leader sends its [heartbeat], and the [silence] after which a
 * node is taken for gone by the leader, or for cut off by itself; every how many entries a snapshot is taken,
 * [snapshotEvery], and how many entries before it the log keeps, [snapshotKeep].
 */
internal class ClusterConfig private constructor(
    val node: Long,
    val listenOn: NodeAddress,
    val peers: Map<Long, NodeAddress>,
    val clusterKey: ByteArray,
    val logDirectory: String,
    val heartbeat: Duration,
    val silence: Duration,
    val snapshotEvery: Long,
    val snapshotKeep: Long,
) {
    companion object {
        /**
         * Returns the configuration that [text] says, whose lines are `name=value` (`node`, `listen`, `peer.<number>`,
         * `key-file`, `log-dir`, and if wanted `heartbeat` and `silence` as `50ms` or `10s`, `snapshot-every` and
         * `snapshot-keep` as a number of entries; empty lines and lines starting with `#` are skipped), or null if
         * anything is missing, unknown or wrong; [note] is told which. [readFile] gives the bytes of the file at a path, or null if it
         * can't be read; the key file must hold exactly the bytes of a key.
         */
        fun parseOrNull(text: String, readFile: (String) -> ByteArray?, note: (String) -> Unit): ClusterConfig? {
            val values = readValuesOrNull(text, note) ?: return null
            val node = values.remove("node")?.let(::numberOrNull)?.takeIf { it > 0 } ?: return fail(note, "node must be a number above 0")
            val listenOn = values.remove("listen")?.let(NodeAddress::ofOrNull) ?: return fail(note, "listen must be an IPv4 address and a port, as 127.0.0.1:7001")
            val keyFile = values.remove("key-file") ?: return fail(note, "key-file is missing")
            val logDirectory = values.remove("log-dir") ?: return fail(note, "log-dir is missing")
            val heartbeat = values.remove("heartbeat")
                ?.let { durationOrNull(it, HEARTBEAT_RANGE) ?: return fail(note, "heartbeat must be a time from 10ms to 500ms, as 50ms") }
                ?: RaftNode.DEFAULT_HEARTBEAT
            val silence = values.remove("silence")
                ?.let { durationOrNull(it, SILENCE_RANGE) ?: return fail(note, "silence must be a time from 2s to 10m, as 10s") }
                ?: DEFAULT_SILENCE
            val snapshotEvery = values.remove("snapshot-every")
                ?.let { numberOrNull(it)?.takeIf { n -> n in SNAPSHOT_EVERY_RANGE } ?: return fail(note, "snapshot-every must be a number from 10 to 1000000") }
                ?: RaftNode.DEFAULT_SNAPSHOT_EVERY
            val snapshotKeep = values.remove("snapshot-keep")
                ?.let { numberOrNull(it)?.takeIf { n -> n in SNAPSHOT_KEEP_RANGE } ?: return fail(note, "snapshot-keep must be a number from 1 to 1000000") }
                ?: RaftNode.DEFAULT_SNAPSHOT_KEEP
            val peers = mutableMapOf<Long, NodeAddress>()
            for ((name, value) in values.toMap()) {
                val number = name.removePrefix(PEER_PREFIX).takeIf { name.startsWith(PEER_PREFIX) }?.let(::numberOrNull)?.takeIf { it > 0 }
                    ?: return fail(note, "unknown name $name")
                peers[number] = NodeAddress.ofOrNull(value) ?: return fail(note, "$name must be an IPv4 address and a port")
            }
            if (peers.isEmpty()) return fail(note, "there is no peer.<number>")
            if (node in peers) return fail(note, "peer.$node is this node")
            val key = readFile(keyFile) ?: return fail(note, "key-file $keyFile can't be read")
            if (key.size != NodeLink.KEY_BYTES) return fail(note, "key-file $keyFile must hold ${NodeLink.KEY_BYTES} bytes, not ${key.size}")
            return ClusterConfig(node, listenOn, peers, key, logDirectory, heartbeat, silence, snapshotEvery, snapshotKeep)
        }

        private fun fail(note: (String) -> Unit, reason: String): ClusterConfig? {
            note("cluster file: $reason")
            return null
        }

        // The names and values of the lines, or null if a line has no name or a name comes twice.
        private fun readValuesOrNull(text: String, note: (String) -> Unit): MutableMap<String, String>? {
            val values = mutableMapOf<String, String>()
            for (line in text.lines().map(String::trim).filter { it.isNotEmpty() && it.first() != COMMENT_MARK }) {
                val name = line.substringBefore('=').trim()
                if (name.isEmpty() || '=' !in line) return fail(note, "this line is not name=value: $line").let { null }
                if (values.put(name, line.substringAfter('=').trim()) != null) return fail(note, "$name is given twice").let { null }
            }
            return values
        }

        private fun numberOrNull(text: String): Long? = text.toLongOrNull()

        private fun durationOrNull(text: String, range: ClosedRange<Duration>): Duration? =
            Duration.parseOrNull(text)?.takeIf { it in range }
    }
}
