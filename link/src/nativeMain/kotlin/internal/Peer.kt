package io.github.dandidev.sshc.link.internal

import io.github.dandidev.sshc.link.NodeAddress
import kotlin.time.Duration

/** How far a connection is: it is made, the ends exchange numbers, prove the key, and then carry packets. */
internal enum class Phase {
    /** There is no connection. */
    NONE,

    /** The connection is dialed and not yet made. */
    CONNECTING,

    /** The dialer has sent its number and waits for the other end's. */
    AWAITING_NUMBER,

    /** The keys are made, and the other end's first sealed packet, which proves its key, is awaited. */
    AWAITING_PROOF,

    /** Both ends have proved the key, and packets go. */
    UP,
}

/**
 * Another node of the cluster as the link knows it: its [address], whether this node [dials] it, the packets that
 * wait to go to it, and its connection if there is one. The packets stay when a connection is lost, as the next one
 * sends them. Reactor thread only.
 */
internal class Peer(val node: Long, val address: NodeAddress, val dials: Boolean) {
    /** The socket of the connection, or null if there is none. */
    var fd: Int? = null
        private set

    /** How far the connection is. */
    var phase = Phase.NONE

    /** When the connection began, or its phase last changed before it was up, for the time a greeting may take. */
    var since: Duration = Duration.ZERO

    /** The number this node drew for the connection it dialed, until the session is made. */
    var ownNumber = ByteArray(0)

    /** The keys of the connection, once the numbers are exchanged. */
    var session: Session? = null

    /** Whether epoll is told to wake for the socket's being writable. */
    var watchesWriting = false

    /** Whether packets are being dropped for the queue's limit, so that this is noted once. */
    var isDropping = false

    /** The packets of what arrives on the connection, cut. */
    var reader = FrameReader()

    /** When a lost connection that is dialed is dialed again. */
    var retryAt: Duration = Duration.ZERO

    // What goes before the queue on a connection: the numbers and proofs, already framed.
    private var greeting = ByteArray(0)
    private var greetingSent = 0
    private val queue = ArrayDeque<ByteArray>()

    // The packet at the head of the queue as it goes out, sealed once, as its count is used once.
    private var sealedHead: ByteArray? = null
    private var headSent = 0
    private var queuedBytes = 0

    /** Whether anything waits to be written: the greeting, or once the connection is up, the queue. */
    val hasToWrite: Boolean get() = greetingSent < greeting.size || (phase == Phase.UP && queue.isNotEmpty())

    /** Starts a connection on [socket] in [startPhase] at [now], with [greetWith] to go first. */
    fun connect(socket: Int, startPhase: Phase, now: Duration, greetWith: ByteArray) {
        forget()
        fd = socket
        phase = startPhase
        since = now
        greeting = greetWith
    }

    /** Adds [more], already framed, to what goes before the queue. */
    fun greetAlso(more: ByteArray) {
        greeting += more
    }

    /** Forgets the connection, wiping its keys and keeping the queue. */
    fun disconnect() {
        forget()
        fd = null
    }

    /**
     * Queues [packet], and drops the oldest packets, but never the newest nor one that has begun to go out, while the
     * queue holds more than [maxBytes]; returns whether it dropped any.
     */
    fun enqueue(packet: ByteArray, maxBytes: Int): Boolean {
        queue.addLast(packet)
        queuedBytes += packet.size
        var dropped = false
        while (queuedBytes > maxBytes) {
            val index = if (sealedHead != null) 1 else 0
            if (index >= queue.size - 1) break
            queuedBytes -= queue.removeAt(index).size
            dropped = true
        }
        return dropped
    }

    /** Writes as much of the greeting and, once up, the queue as the socket takes; returns false if the socket failed. */
    fun write(): Boolean {
        val socket = checkNotNull(fd)
        while (greetingSent < greeting.size) {
            val count = writeTo(socket, greeting, greetingSent)
            if (count < 0) return false
            greetingSent += count
            if (greetingSent < greeting.size) return true
        }
        while (phase == Phase.UP && queue.isNotEmpty()) {
            val wire = sealedHead ?: encodeFrame(checkNotNull(session).seal(queue.first())).also { sealedHead = it }
            val count = writeTo(socket, wire, headSent)
            if (count < 0) return false
            headSent += count
            if (headSent < wire.size) return true
            queuedBytes -= queue.removeFirst().size
            sealedHead = null
            headSent = 0
        }
        if (queue.isEmpty()) isDropping = false
        return true
    }

    private fun forget() {
        session?.wipe()
        session = null
        ownNumber = ByteArray(0)
        phase = Phase.NONE
        greeting = ByteArray(0)
        greetingSent = 0
        sealedHead = null
        headSent = 0
        watchesWriting = false
        reader = FrameReader()
    }
}
