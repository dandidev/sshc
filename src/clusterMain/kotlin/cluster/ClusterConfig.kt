package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.link.NodeAddress
import io.github.dandidev.sshc.node.NodeId
import io.github.dandidev.sshc.raft.RaftNode
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val MEMBER_PREFIX = "node."
private const val MIN_MEMBERS = 2
private const val LABEL = "cluster config"

// libraft's election time is 1 s: a heartbeat must come well within it, and quicker than 10 ms is only load.
private val HEARTBEAT_RANGE = 10.milliseconds..500.milliseconds

// Shorter than 2 s takes a slow node for a dead one; longer than 10 minutes keeps the ghosts of a dead one too long.
private val SILENCE_RANGE = 2.seconds..10.minutes

/**
 * What every node of a cluster has the same, from the file that all of them are given: the [members] by number with
 * the address each listens on, how often a leader sends its [heartbeat], and the [silence] after which a node is
 * taken for gone by the leader, or for cut off by itself.
 */
internal class ClusterConfig private constructor(
    val members: Map<NodeId, NodeAddress>,
    val heartbeat: Duration,
    val silence: Duration,
) {
    companion object {
        /**
         * Returns the configuration that [text] says, whose lines are `name=value` (`node.<number>` for each member
         * with its address, and if wanted `heartbeat` and `silence` as `50ms` or `10s`; empty lines and lines starting
         * with `#` are skipped), or null if anything is missing, unknown or wrong; [note] is told which.
         */
        fun parseOrNull(text: String, note: (String) -> Unit): ClusterConfig? {
            val lines = ConfigLines.parseOrNull(text, LABEL, note) ?: return null
            val heartbeat = lines.take("heartbeat")
                ?.let { ConfigLines.durationOrNull(it, HEARTBEAT_RANGE) ?: return lines.fail("heartbeat must be a time from ${HEARTBEAT_RANGE.start} to ${HEARTBEAT_RANGE.endInclusive}, as 50ms") }
                ?: RaftNode.DEFAULT_HEARTBEAT
            val silence = lines.take("silence")
                ?.let { ConfigLines.durationOrNull(it, SILENCE_RANGE) ?: return lines.fail("silence must be a time from ${SILENCE_RANGE.start} to ${SILENCE_RANGE.endInclusive}, as 10s") }
                ?: DEFAULT_SILENCE
            val members = mutableMapOf<NodeId, NodeAddress>()
            for ((name, value) in lines.left()) {
                val number = name.removePrefix(MEMBER_PREFIX).takeIf { name.startsWith(MEMBER_PREFIX) }
                    ?.let(ConfigLines::numberOrNull)?.takeIf { it > 0 }
                    ?: return lines.fail("unknown name $name")
                members[NodeId(number)] = NodeAddress.ofOrNull(value) ?: return lines.fail("$name must be an IPv4 address and a port, as 127.0.0.1:7001")
            }
            if (members.size < MIN_MEMBERS) return lines.fail("there must be at least $MIN_MEMBERS lines node.<number>")
            return ClusterConfig(members, heartbeat, silence)
        }
    }
}
