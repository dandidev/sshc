package io.github.dandidev.sshc.link.internal

import io.github.dandidev.sshc.link.NodeAddress
import io.github.dandidev.sshc.node.NodeId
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
 * wait to go to it, and its connection if there is one, which goes from phase to phase only by its own methods. The
 * packets stay when a connection is lost, as the next one sends them. Reactor thread only.
 */
internal class Peer(val node: NodeId, val address: NodeAddress, val dials: Boolean) {
    /** The socket of the connection, or null if there is none. */
    var fd: Int? = null
        private set

    /** How far the connection is. */
    var phase = Phase.NONE
        private set

    /** When the connection began, or its phase last changed before it was up, for the time a greeting may take. */
    var since: Duration = Duration.ZERO
        private set

    /** The number this node drew for the connection it dialed, until the session is made. */
    var ownNumber = ByteArray(0)
        private set

    /** The keys of the connection, once the numbers are exchanged. */
    var session: Session? = null
        private set

    /** Whether epoll is to wake for the socket's being writable, as the link last told it. */
    var watchesWriting = false
        private set

    /** The packets of what arrives on the connection, cut; long ones only after the proof. */
    var reader = FrameReader(UNPROVEN_FRAMES)
        private set

    /** When a connection that this node dials is dialed next. */
    var retryAt: Duration = Duration.ZERO
        private set

    // Whether packets are being dropped for the queue's limit, so that this is told once.
    private var isDropping = false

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

    /**
     * Starts the connection this node dialed on [socket] at [now]; it is to be watched for writing, which tells when
     * it is made.
     */
    fun dial(socket: Int, now: Duration) {
        start(socket, Phase.CONNECTING, now)
        watchesWriting = true
    }

    /**
     * Takes the made connection further at [now]: this node's number [own], which it drew, goes out in [greeting],
     * and the other end's is awaited.
     */
    fun sendNumber(own: ByteArray, greeting: ByteArray, now: Duration) {
        ownNumber = own
        this.greeting += greeting
        phase = Phase.AWAITING_NUMBER
        since = now
    }

    /** Takes the other end's number: the keys are [made], and [proof] goes out; the other end's proof is awaited. */
    fun takeKeys(made: Session, proof: ByteArray) {
        session = made
        greeting += proof
        phase = Phase.AWAITING_PROOF
    }

    /**
     * Takes the connection that the node dialed to this one on [socket] at [now], which has proved the cluster's key
     * with [made] and has been answered: it is up, and [read] has cut its first bytes already.
     */
    fun accept(socket: Int, now: Duration, read: FrameReader, made: Session) {
        start(socket, Phase.UP, now)
        reader = read
        session = made
    }

    /** Marks the connection up: the other end has proved the key, and packets go. */
    fun prove() {
        phase = Phase.UP
    }

    /** Notes whether epoll is told to wake for the socket's being writable. */
    fun watchWriting(wants: Boolean) {
        watchesWriting = wants
    }

    /** Forgets the connection, wiping its keys and keeping the queue; one this node dials is dialed again at [retryAt]. */
    fun disconnect(retryAt: Duration) {
        forget()
        fd = null
        if (dials) this.retryAt = retryAt
    }

    /** Puts off the next dial to [retryAt], as this one couldn't start. */
    fun dialAgainAt(retryAt: Duration) {
        this.retryAt = retryAt
    }

    /**
     * Queues [packet], and drops the oldest packets, but never the newest nor one that has begun to go out, while the
     * queue holds more than [maxBytes]; returns whether it began to drop, which is once until the queue is empty again.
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
        if (!dropped || isDropping) return false
        isDropping = true
        return true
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

    private fun start(socket: Int, startPhase: Phase, now: Duration) {
        forget()
        fd = socket
        phase = startPhase
        since = now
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
        reader = FrameReader(UNPROVEN_FRAMES)
    }
}
