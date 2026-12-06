package io.github.dandidev.sshc.link.internal

import io.github.dandidev.sshc.link.NodeAddress
import kotlin.time.Duration

/**
 * Another node of the cluster as the link knows it: its [address], whether this node [dials] it, the packets that
 * wait to go to it, and its connection if there is one. The packets stay when a connection is lost, as the next one
 * sends them. Reactor thread only.
 */
internal class Peer(val node: Long, val address: NodeAddress, val dials: Boolean) {
    /** The socket of the connection, or null if there is none. */
    var fd: Int? = null

    /** Whether the connection is dialed and not yet made. */
    var isConnecting = false

    /** Whether the connection is made and the other end has said who it is, so that the link is worth a line in the log. */
    var isUp = false

    /** Whether epoll is told to wake for the socket's being writable. */
    var watchesWriting = false

    /** Whether packets are being dropped for the queue's limit, so that this is noted once. */
    var isDropping = false

    /** The packets of what arrives on the connection, cut. */
    var reader = FrameReader()

    /** When a lost connection that is dialed is dialed again. */
    var retryAt: Duration = Duration.ZERO

    // What goes before the queue on a new connection: the greeting, in the form of a packet.
    private var greeting = ByteArray(0)
    private var greetingSent = 0
    private val queue = ArrayDeque<ByteArray>()
    private var headSent = 0
    private var queuedBytes = 0

    /** Whether anything waits to be written. */
    val hasToWrite: Boolean get() = greetingSent < greeting.size || queue.isNotEmpty()

    /** Starts a connection on [socket] that sends [greetWith] first, if any, and then the whole queue again. */
    fun connect(socket: Int, isDialed: Boolean, greetWith: ByteArray) {
        fd = socket
        isConnecting = isDialed
        greeting = greetWith
        greetingSent = 0
        headSent = 0
        watchesWriting = false
        reader = FrameReader()
    }

    /** Forgets the connection, keeping the queue. */
    fun disconnect() {
        fd = null
        isConnecting = false
        isUp = false
        watchesWriting = false
        reader = FrameReader()
    }

    /** Sets what goes first on the connection that has just been made. */
    fun greet(greetWith: ByteArray) {
        greeting = greetWith
        greetingSent = 0
    }

    /**
     * Queues [frame], and drops the oldest packets, but never the newest nor one half sent, while the queue holds more
     * than [maxBytes]; returns whether it dropped any.
     */
    fun enqueue(frame: ByteArray, maxBytes: Int): Boolean {
        queue.addLast(frame)
        queuedBytes += frame.size
        var dropped = false
        while (queuedBytes > maxBytes) {
            val index = if (headSent > 0) 1 else 0
            if (index >= queue.size - 1) break
            queuedBytes -= queue.removeAt(index).size
            dropped = true
        }
        if (queue.isEmpty()) isDropping = false
        return dropped
    }

    /** Writes as much of the greeting and the queue as the socket takes; returns false if the socket failed. */
    fun write(): Boolean {
        val socket = checkNotNull(fd)
        while (greetingSent < greeting.size) {
            val count = writeTo(socket, greeting, greetingSent)
            if (count < 0) return false
            greetingSent += count
            if (greetingSent < greeting.size) return true
        }
        while (queue.isNotEmpty()) {
            val head = queue.first()
            val count = writeTo(socket, head, headSent)
            if (count < 0) return false
            headSent += count
            if (headSent < head.size) return true
            queue.removeFirst()
            queuedBytes -= head.size
            headSent = 0
        }
        isDropping = false
        return true
    }
}
