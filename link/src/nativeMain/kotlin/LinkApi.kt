package io.github.dandidev.sshc.link

import io.github.dandidev.sshc.link.internal.TcpNodeLink
import io.github.dandidev.sshc.node.NodeId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// The API of the module `link`: the only file that declares anything public. A [NodeLink] is told what to send to
// which node, and says what came from which. Bytes only: what they mean is the caller's.

/**
 * The place a node listens: an IPv4 number, of four parts from 0 to 255, and a port from 1 to 65535. A name is never
 * looked up, as that could block, so there is no address of a name.
 */
public class NodeAddress private constructor(
    /** The four parts of the IPv4 number, first to last. */
    public val parts: List<Int>,
    /** The port. */
    public val port: Int,
) {
    override fun equals(other: Any?): Boolean = other is NodeAddress && other.parts == parts && other.port == port

    override fun hashCode(): Int = 31 * parts.hashCode() + port

    override fun toString(): String = "${parts.joinToString(".")}:$port"

    public companion object {
        private const val PARTS = 4
        private const val MAX_PART = 255
        private val PORTS = 1..65535

        /** Returns the address that [text] says, as `127.0.0.1:7001`, or null if it is not one. */
        public fun ofOrNull(text: String): NodeAddress? {
            val port = text.substringAfterLast(':', "").toIntOrNull()?.takeIf { it in PORTS } ?: return null
            val parts = text.substringBeforeLast(':', "").split('.').map { part ->
                part.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.toIntOrNull()?.takeIf { it <= MAX_PART } ?: return null
            }
            return if (parts.size == PARTS) NodeAddress(parts, port) else null
        }
    }
}

/** One packet of bytes that the node [from] sent. */
public class Received(public val from: NodeId, public val bytes: ByteArray)

/** The limits and times of a [NodeLink], which a test may make smaller. */
public data class LinkSettings(
    /** How long a node waits after a failed or lost connection before it dials again. */
    val reconnectAfter: Duration = 1.seconds,
    /** How long a connection that hasn't said who it is may stay open. */
    val helloWithin: Duration = 5.seconds,
    /** How many bytes wait for each node; over it, the oldest packets are dropped, which Raft stands. */
    val maxQueuedBytes: Int = 64 * 1024 * 1024,
    /** How many connections that haven't proved the cluster's key may be open; over it, the oldest is closed. */
    val maxStrangers: Int = 32,
)

/**
 * The connections of one node to the others, and the one way into the module. Nothing blocks: a call only does what
 * the sockets take now. The node with the lower number dials the higher, so two nodes never hold two connections, and a
 * connection that doesn't begin with the number of a lower node of the cluster is closed. Every connection is proved
 * and sealed with the cluster's key: a packet that wasn't sealed with it, or is replayed, dropped or moved, closes the
 * connection. Reactor thread only.
 */
public interface NodeLink {
    /**
     * A descriptor that is readable whenever [takeReceived] or [flush] has something to do, to be handed to the one
     * that waits for the reactor.
     */
    public val wakeFd: Int

    /**
     * Queues [bytes] as one packet for [node], which is sent by [flush]; a node that isn't in the cluster gets nothing,
     * and nor does a packet over [MAX_PACKET_BYTES].
     */
    public fun queue(node: NodeId, bytes: ByteArray)

    /** Dials the nodes that are due, and sends what the sockets take of what was queued. */
    public fun flush()

    /** Accepts, finishes connections, reads what has arrived, and returns it in the order it came from each node. */
    public fun takeReceived(): List<Received>

    /** Returns how long it is until a connection is to be dialed or closed for lack of a greeting, or [Duration.INFINITE]. */
    public fun timeUntilDue(): Duration

    /** Closes every connection and the listening socket. */
    public fun close()

    public companion object {
        /**
         * Returns the link of node [self], listening on [listenOn] and dialing the nodes of [peers] by their number
         * (those of the cluster other than [self]), or null if it can't listen or [clusterKey] isn't [KEY_BYTES] long;
         * [note] is told what is worth a line in the log, never a key. [clock] is monotonic.
         */
        public fun startOrNull(
            self: NodeId,
            listenOn: NodeAddress,
            peers: Map<NodeId, NodeAddress>,
            clusterKey: ByteArray,
            clock: () -> Duration,
            settings: LinkSettings = LinkSettings(),
            note: (String) -> Unit,
        ): NodeLink? {
            if (clusterKey.size != KEY_BYTES) {
                note("the cluster key must be $KEY_BYTES bytes")
                return null
            }
            return TcpNodeLink(self, peers, clusterKey.copyOf(), clock, settings, note).takeIf { it.tryStart(listenOn) }
        }

        /** The size of the cluster's key, in bytes. */
        public const val KEY_BYTES: Int = io.github.dandidev.sshc.link.internal.KEY_BYTES

        /** The most bytes one packet may hold. */
        public const val MAX_PACKET_BYTES: Int = io.github.dandidev.sshc.link.internal.MAX_PACKET_BYTES
    }
}
