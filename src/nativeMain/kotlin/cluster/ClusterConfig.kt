package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.link.NodeLink
import io.github.dandidev.sshc.link.NodeAddress

private const val MIN_PORT = 1
private const val MAX_PORT = 65535
private const val IPV4_PARTS = 4
private const val MAX_IPV4_PART = 255
private const val PEER_PREFIX = "peer."
private const val COMMENT_MARK = '#'

/**
 * What a node needs to join a cluster, from the file named on the command line: the node's own [node] number and the
 * address it listens on, the [peers] by number, the [clusterKey] that proves and seals what the nodes send, and the
 * [logDirectory] where its Raft log is kept.
 */
internal class ClusterConfig private constructor(
    val node: Long,
    val listenOn: NodeAddress,
    val peers: Map<Long, NodeAddress>,
    val clusterKey: ByteArray,
    val logDirectory: String,
) {
    companion object {
        /**
         * Returns the configuration that [text] says, whose lines are `name=value` (`node`, `listen`, `peer.<number>`,
         * `key-file`, `log-dir`; empty lines and lines starting with `#` are skipped), or null if anything is missing,
         * unknown or wrong; [note] is told which. [readFile] gives the bytes of the file at a path, or null if it
         * can't be read; the key file must hold exactly the bytes of a key.
         */
        fun parseOrNull(text: String, readFile: (String) -> ByteArray?, note: (String) -> Unit): ClusterConfig? {
            val values = readValuesOrNull(text, note) ?: return null
            val node = values.remove("node")?.let(::numberOrNull)?.takeIf { it > 0 } ?: return fail(note, "node must be a number above 0")
            val listenOn = values.remove("listen")?.let(::addressOrNull) ?: return fail(note, "listen must be an IPv4 address and a port, as 127.0.0.1:7001")
            val keyFile = values.remove("key-file") ?: return fail(note, "key-file is missing")
            val logDirectory = values.remove("log-dir") ?: return fail(note, "log-dir is missing")
            val peers = mutableMapOf<Long, NodeAddress>()
            for ((name, value) in values.toMap()) {
                val number = name.removePrefix(PEER_PREFIX).takeIf { name.startsWith(PEER_PREFIX) }?.let(::numberOrNull)?.takeIf { it > 0 }
                    ?: return fail(note, "unknown name $name")
                peers[number] = addressOrNull(value) ?: return fail(note, "$name must be an IPv4 address and a port")
            }
            if (peers.isEmpty()) return fail(note, "there is no peer.<number>")
            if (node in peers) return fail(note, "peer.$node is this node")
            val key = readFile(keyFile) ?: return fail(note, "key-file $keyFile can't be read")
            if (key.size != NodeLink.KEY_BYTES) return fail(note, "key-file $keyFile must hold ${NodeLink.KEY_BYTES} bytes, not ${key.size}")
            return ClusterConfig(node, listenOn, peers, key, logDirectory)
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

        private fun addressOrNull(text: String): NodeAddress? {
            val host = text.substringBeforeLast(':', "")
            val port = text.substringAfterLast(':', "").toIntOrNull()?.takeIf { it in MIN_PORT..MAX_PORT } ?: return null
            val parts = host.split('.')
            val isIpv4 = parts.size == IPV4_PARTS && parts.all { part -> part.all(Char::isDigit) && part.toIntOrNull()?.let { it <= MAX_IPV4_PART } == true }
            return if (isIpv4) NodeAddress(host, port) else null
        }
    }
}
