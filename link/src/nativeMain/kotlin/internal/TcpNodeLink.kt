package io.github.dandidev.sshc.link.internal

import io.github.dandidev.sshc.link.LinkSettings
import io.github.dandidev.sshc.link.NodeAddress
import io.github.dandidev.sshc.link.NodeLink
import io.github.dandidev.sshc.link.Received
import kotlin.time.Duration

private const val NODE_NUMBER_BYTES = 8
private const val ACCEPTS_PER_CALL = 16

/** A connection that has been accepted but hasn't said which node it is, and may not be open for long. */
private class Stranger(val fd: Int, val since: Duration) {
    val reader = FrameReader()
}

/**
 * The link over TCP: a listening socket, a [Peer] for each other node and the strangers not yet greeted, all under one
 * epoll. Reactor thread only.
 */
internal class TcpNodeLink(
    private val self: Long,
    peerAddresses: Map<Long, NodeAddress>,
    private val clock: () -> Duration,
    private val settings: LinkSettings,
    private val note: (String) -> Unit,
) : NodeLink {
    private val epoll = Epoll()
    private val peers = peerAddresses.filterKeys { it != self }.mapValues { (node, address) -> Peer(node, address, dials = self < node) }
    private val peerByFd = mutableMapOf<Int, Peer>()
    private val strangers = mutableMapOf<Int, Stranger>()
    private var listening = -1

    override val wakeFd: Int get() = epoll.fd

    /** Starts listening, which comes before any other call; returns false if it can't, and closes. */
    fun tryStart(listenOn: NodeAddress): Boolean {
        val fd = listenOrNull(listenOn)
        if (fd == null) {
            note("cannot listen for the other nodes on ${listenOn.host}:${listenOn.port}")
            epoll.close()
            return false
        }
        listening = fd
        epoll.add(fd)
        return true
    }

    override fun queue(node: Long, bytes: ByteArray) {
        val peer = peers[node] ?: return
        if (bytes.size > MAX_FRAME_BYTES) {
            note("a packet for node $node is too long to send, and is dropped")
            return
        }
        if (peer.enqueue(encodeFrame(bytes), settings.maxQueuedBytes) && !peer.isDropping) {
            peer.isDropping = true
            note("node $node is not taking what is sent to it: the oldest packets are dropped")
        }
    }

    override fun flush() {
        val now = clock()
        for (peer in peers.values) {
            if (peer.dials && peer.fd == null && now >= peer.retryAt) startDialing(peer, now)
            if (peer.fd != null && !peer.isConnecting) write(peer)
        }
    }

    override fun takeReceived(): List<Received> {
        val received = ArrayList<Received>()
        val now = clock()
        for (ready in epoll.takeReady()) {
            val peer = peerByFd[ready.fd]
            val stranger = strangers[ready.fd]
            when {
                ready.fd == listening -> acceptStrangers(now)
                stranger != null -> readStranger(stranger, received)
                peer != null -> readPeer(peer, ready, received)
            }
        }
        closeSilentStrangers(now)
        return received
    }

    override fun timeUntilDue(): Duration {
        val now = clock()
        val dials = peers.values.filter { it.dials && it.fd == null }.map { it.retryAt }
        val greetings = strangers.values.map { it.since + settings.helloWithin }
        val due = (dials + greetings).minOrNull() ?: return Duration.INFINITE
        return (due - now).coerceAtLeast(Duration.ZERO)
    }

    override fun close() {
        peers.values.forEach { peer -> peer.fd?.let(::closeSocket) }
        strangers.keys.forEach(::closeSocket)
        if (listening >= 0) closeSocket(listening)
        epoll.close()
    }

    private fun startDialing(peer: Peer, now: Duration) {
        val fd = startConnectingOrNull(peer.address)
        if (fd == null) {
            peer.retryAt = now + settings.reconnectAfter
            return
        }
        peer.connect(fd, isDialed = true, greetWith = ByteArray(0))
        peerByFd[fd] = peer
        epoll.add(fd, forWriting = true)
    }

    private fun write(peer: Peer) {
        if (peer.hasToWrite && !peer.write()) {
            lose(peer, "cannot write to")
            return
        }
        val wants = peer.hasToWrite
        if (wants != peer.watchesWriting) {
            epoll.change(checkNotNull(peer.fd), wants)
            peer.watchesWriting = wants
        }
    }

    private fun acceptStrangers(now: Duration) {
        repeat(ACCEPTS_PER_CALL) {
            val fd = acceptOrNull(listening) ?: return
            strangers[fd] = Stranger(fd, now)
            epoll.add(fd)
        }
    }

    private fun readStranger(stranger: Stranger, received: MutableList<Received>) {
        val frames = when (val result = readFrom(stranger.fd)) {
            is ReadResult.Bytes -> try {
                stranger.reader.feed(result.bytes)
            } catch (_: FrameTooLong) {
                dropStranger(stranger, "a connection that sent a packet that is too long before it said who it is")
                return
            }
            ReadResult.Nothing -> return
            ReadResult.Closed -> {
                dropStranger(stranger, null)
                return
            }
        }
        if (frames.isEmpty()) return
        val node = nodeNumberOrNull(frames.first())
        val peer = node?.let { peers[it] }
        if (node == null || peer == null || node >= self) {
            dropStranger(stranger, "a connection that said it was ${node ?: "no node"}, which doesn't dial this node")
            return
        }
        strangers.remove(stranger.fd)
        peer.fd?.let { lose(peer, null) }
        peer.connect(stranger.fd, isDialed = false, greetWith = ByteArray(0))
        peer.reader = stranger.reader
        peerByFd[stranger.fd] = peer
        markUp(peer)
        frames.drop(1).forEach { received += Received(node, it) }
    }

    private fun readPeer(peer: Peer, ready: Readiness, received: MutableList<Received>) {
        val fd = checkNotNull(peer.fd)
        if (peer.isConnecting) {
            if (!ready.isWritable && !ready.hasFailed) return
            if (!isConnected(fd)) {
                lose(peer, null)
                return
            }
            peer.isConnecting = false
            peer.greet(encodeFrame(self.toLittleEndianBytes()))
            markUp(peer)
            return
        }
        if (!ready.isReadable && !ready.hasFailed) return
        when (val result = readFrom(fd)) {
            is ReadResult.Bytes -> try {
                peer.reader.feed(result.bytes).forEach { received += Received(peer.node, it) }
            } catch (_: FrameTooLong) {
                lose(peer, "sent a packet that is too long: closed the link to")
            }
            ReadResult.Nothing -> if (ready.hasFailed) lose(peer, null)
            ReadResult.Closed -> lose(peer, null)
        }
    }

    private fun markUp(peer: Peer) {
        peer.isUp = true
        note("the link to node ${peer.node} is up")
    }

    // Closes the connection of [peer]; [reason] is a line for the log, which a link that was up gets anyway.
    private fun lose(peer: Peer, reason: String?) {
        val fd = checkNotNull(peer.fd)
        epoll.remove(fd)
        closeSocket(fd)
        peerByFd.remove(fd)
        if (reason != null) note("$reason node ${peer.node}")
        if (peer.isUp) note("the link to node ${peer.node} is down")
        peer.disconnect()
        if (peer.dials) peer.retryAt = clock() + settings.reconnectAfter
    }

    private fun dropStranger(stranger: Stranger, reason: String?) {
        if (reason != null) note("refused $reason")
        epoll.remove(stranger.fd)
        closeSocket(stranger.fd)
        strangers.remove(stranger.fd)
    }

    private fun closeSilentStrangers(now: Duration) {
        strangers.values.filter { now - it.since >= settings.helloWithin }.forEach { dropStranger(it, "a connection that didn't say who it is in time") }
    }

    private fun nodeNumberOrNull(hello: ByteArray): Long? {
        if (hello.size != NODE_NUMBER_BYTES) return null
        return hello.foldIndexed(0L) { i, acc, byte -> acc or ((byte.toLong() and 0xff) shl (i * 8)) }
    }

    private fun Long.toLittleEndianBytes() = ByteArray(NODE_NUMBER_BYTES) { i -> (this shr (i * 8)).toByte() }
}
