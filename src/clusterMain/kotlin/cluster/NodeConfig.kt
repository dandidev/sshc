package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.link.NodeLink
import io.github.dandidev.sshc.node.NodeId
import io.github.dandidev.sshc.raft.RaftNode

private const val LABEL = "node config"

// Entries: a snapshot more often than every 10 is only work, and a log longer than a million entries only disk.
private val SNAPSHOT_EVERY_RANGE = 10L..1_000_000L
private val SNAPSHOT_KEEP_RANGE = 1L..1_000_000L

/**
 * What differs from node to node, from the file of this node: its own [node] number, the [clusterKey] that proves and
 * seals what the nodes send, the [logDirectory] where its Raft log is kept, every how many entries a snapshot is
 * taken, [snapshotEvery], and how many entries before it the log keeps, [snapshotKeep]. The rest a node has from the
 * [ClusterConfig].
 */
internal class NodeConfig private constructor(
    val node: NodeId,
    val clusterKey: ByteArray,
    val logDirectory: String,
    val snapshotEvery: Long,
    val snapshotKeep: Long,
) {
    companion object {
        /**
         * Returns the configuration that [text] says, whose lines are `name=value` (`node`, `key-file`, `log-dir`,
         * and if wanted `snapshot-every` and `snapshot-keep` as a number of entries; empty lines and lines starting
         * with `#` are skipped), or null if anything is missing, unknown or wrong; [note] is told which. [readFile]
         * gives the bytes of the file at a path, or null if it can't be read; the key file must hold exactly the bytes
         * of a key.
         */
        fun parseOrNull(text: String, readFile: (String) -> ByteArray?, note: (String) -> Unit): NodeConfig? {
            val lines = ConfigLines.parseOrNull(text, LABEL, note) ?: return null
            val node = lines.take("node")?.let(ConfigLines::numberOrNull)?.takeIf { it > 0 }?.let(::NodeId) ?: return lines.fail("node must be a number above 0")
            val keyFile = lines.take("key-file") ?: return lines.fail("key-file is missing")
            val logDirectory = lines.take("log-dir") ?: return lines.fail("log-dir is missing")
            val snapshotEvery = lines.take("snapshot-every")
                ?.let { ConfigLines.numberOrNull(it)?.takeIf { n -> n in SNAPSHOT_EVERY_RANGE } ?: return lines.fail("snapshot-every must be a number from ${SNAPSHOT_EVERY_RANGE.first} to ${SNAPSHOT_EVERY_RANGE.last}") }
                ?: RaftNode.DEFAULT_SNAPSHOT_EVERY
            val snapshotKeep = lines.take("snapshot-keep")
                ?.let { ConfigLines.numberOrNull(it)?.takeIf { n -> n in SNAPSHOT_KEEP_RANGE } ?: return lines.fail("snapshot-keep must be a number from ${SNAPSHOT_KEEP_RANGE.first} to ${SNAPSHOT_KEEP_RANGE.last}") }
                ?: RaftNode.DEFAULT_SNAPSHOT_KEEP
            lines.left().keys.firstOrNull()?.let { return lines.fail("unknown name $it") }
            val key = readFile(keyFile) ?: return lines.fail("key-file $keyFile can't be read")
            if (key.size != NodeLink.KEY_BYTES) return lines.fail("key-file $keyFile must hold ${NodeLink.KEY_BYTES} bytes, not ${key.size}")
            return NodeConfig(node, key, logDirectory, snapshotEvery, snapshotKeep)
        }
    }
}
