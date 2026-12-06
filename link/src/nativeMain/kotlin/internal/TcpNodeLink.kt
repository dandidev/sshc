package io.github.dandidev.sshc.link.internal

import io.github.dandidev.sshc.link.LinkSettings
import io.github.dandidev.sshc.link.NodeAddress
import io.github.dandidev.sshc.link.NodeLink
import io.github.dandidev.sshc.link.Received
import kotlin.time.Duration

private const val NODE_NUMBER_BYTES = 8
private const val GREETING_BYTES = NODE_NUMBER_BYTES + NONCE_BYTES
private const val ACCEPTS_PER_CALL = 16

/** A connection that has been accepted but hasn't said which node it is, and may not be open for long. */
private class Stranger(val fd: Int, val since: Duration) {
    val reader = FrameReader()
}

/**
 * The link over TCP: a listening socket, a [Peer] for each other node and the strangers not yet greeted, all under one
 * epoll. A connection begins with the dialer's number and a number it draws; the other end answers with one of its own,
 * both make the keys of the [Session] from them and [clusterKey], and each sends a sealed empty packet as its proof.
 * Reactor thread only.
 */
internal class TcpNodeLink(
    private val self: Long,
    peerAddresses: Map<Long, NodeAddress>,
    private val clusterKey: ByteArray,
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
            Cipher.wipe(clusterKey)
            epoll.close()
            return false
        }
        listening = fd
        epoll.add(fd)
        return true
    }

    override fun queue(node: Long, bytes: ByteArray) {
        val peer = peers[node] ?: return
        if (bytes.size > MAX_PACKET_BYTES) {
            note("a packet for node $node is too long to send, and is dropped")
            return
        }
        if (peer.enqueue(bytes, settings.maxQueuedBytes) && !peer.isDropping) {
            peer.isDropping = true
            note("node $node is not taking what is sent to it: the oldest packets are dropped")
        }
    }

    override fun flush() {
        val now = clock()
        for (peer in peers.values) {
            if (peer.dials && peer.fd == null && now >= peer.retryAt) startDialing(peer, now)
            if (peer.fd != null && peer.phase != Phase.CONNECTING) write(peer)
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
                stranger != null -> readStranger(stranger, now, received)
                peer != null -> readPeer(peer, ready, now, received)
            }
        }
        closeSlowGreetings(now)
        return received
    }

    override fun timeUntilDue(): Duration {
        val now = clock()
        val dials = peers.values.filter { it.dials && it.fd == null }.map { it.retryAt }
        val greetings = strangers.values.map { it.since + settings.helloWithin } +
            peers.values.filter { it.fd != null && it.phase != Phase.UP }.map { it.since + settings.helloWithin }
        val due = (dials + greetings).minOrNull() ?: return Duration.INFINITE
        return (due - now).coerceAtLeast(Duration.ZERO)
    }

    override fun close() {
        peers.values.forEach { peer ->
            peer.fd?.let(::closeSocket)
            peer.disconnect()
        }
        strangers.keys.forEach(::closeSocket)
        if (listening >= 0) closeSocket(listening)
        epoll.close()
        Cipher.wipe(clusterKey)
    }

    private fun startDialing(peer: Peer, now: Duration) {
        val fd = startConnectingOrNull(peer.address)
        if (fd == null) {
            peer.retryAt = now + settings.reconnectAfter
            return
        }
        peer.connect(fd, Phase.CONNECTING, now, greetWith = ByteArray(0))
        peerByFd[fd] = peer
        // Writable is when the connection is made; once it is, write() takes this away again when nothing waits.
        epoll.add(fd, forWriting = true)
        peer.watchesWriting = true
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

    private fun readStranger(stranger: Stranger, now: Duration, received: MutableList<Received>) {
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
        val greeting = frames.first()
        val node = if (greeting.size == GREETING_BYTES) greeting.copyOf(NODE_NUMBER_BYTES).toNodeNumber() else null
        val peer = node?.let { peers[it] }
        if (node == null || peer == null || node >= self) {
            dropStranger(stranger, "a connection that said it was ${node ?: "no node"}, which doesn't dial this node")
            return
        }
        strangers.remove(stranger.fd)
        peer.fd?.let { lose(peer, null) }
        val dialerNumber = greeting.copyOfRange(NODE_NUMBER_BYTES, GREETING_BYTES)
        val ownNumber = Cipher.randomBytes(NONCE_BYTES)
        val session = Session.of(clusterKey, node, self, dialerNumber, ownNumber, isDialer = false)
        peer.connect(stranger.fd, Phase.AWAITING_PROOF, now, greetWith = encodeFrame(ownNumber) + encodeFrame(session.seal(ByteArray(0))))
        peer.session = session
        peer.reader = stranger.reader
        peerByFd[stranger.fd] = peer
        takeFrames(peer, frames.drop(1), received)
    }

    private fun readPeer(peer: Peer, ready: Readiness, now: Duration, received: MutableList<Received>) {
        val fd = checkNotNull(peer.fd)
        if (peer.phase == Phase.CONNECTING) {
            if (!ready.isWritable && !ready.hasFailed) return
            if (!isConnected(fd)) {
                lose(peer, null)
                return
            }
            peer.ownNumber = Cipher.randomBytes(NONCE_BYTES)
            peer.greetAlso(encodeFrame(self.toNodeBytes() + peer.ownNumber))
            peer.phase = Phase.AWAITING_NUMBER
            peer.since = now
            return
        }
        if (!ready.isReadable && !ready.hasFailed) return
        when (val result = readFrom(fd)) {
            is ReadResult.Bytes -> try {
                takeFrames(peer, peer.reader.feed(result.bytes), received)
            } catch (_: FrameTooLong) {
                lose(peer, "sent a packet that is too long: closed the link to")
            }
            ReadResult.Nothing -> if (ready.hasFailed) lose(peer, null)
            ReadResult.Closed -> lose(peer, null)
        }
    }

    // What the frames from [peer] mean depends on how far the connection is; one that doesn't fit closes it.
    private fun takeFrames(peer: Peer, frames: List<ByteArray>, received: MutableList<Received>) {
        for (frame in frames) {
            if (peer.fd == null) return
            when (peer.phase) {
                Phase.AWAITING_NUMBER -> takeNumber(peer, frame)
                Phase.AWAITING_PROOF -> takeProof(peer, frame)
                Phase.UP -> {
                    val packet = checkNotNull(peer.session).openOrNull(frame)
                    if (packet == null) lose(peer, "sent a packet that was not sealed with the cluster's key: closed the link to") else received += Received(peer.node, packet)
                }
                Phase.NONE, Phase.CONNECTING -> return
            }
        }
    }

    private fun takeNumber(peer: Peer, number: ByteArray) {
        if (number.size != NONCE_BYTES) {
            lose(peer, "sent a number that is not one: closed the link to")
            return
        }
        val session = Session.of(clusterKey, self, peer.node, peer.ownNumber, number, isDialer = true)
        peer.session = session
        peer.greetAlso(encodeFrame(session.seal(ByteArray(0))))
        peer.phase = Phase.AWAITING_PROOF
    }

    private fun takeProof(peer: Peer, proof: ByteArray) {
        val opened = checkNotNull(peer.session).openOrNull(proof)
        if (opened == null || opened.isNotEmpty()) {
            lose(peer, "did not prove the cluster's key: closed the link to")
            return
        }
        peer.phase = Phase.UP
        note("the link to node ${peer.node} is up")
    }

    // Closes the connection of [peer]; [reason] is a line for the log, which a link that was up gets anyway.
    private fun lose(peer: Peer, reason: String?) {
        val fd = checkNotNull(peer.fd)
        val wasUp = peer.phase == Phase.UP
        epoll.remove(fd)
        closeSocket(fd)
        peerByFd.remove(fd)
        if (reason != null) note("$reason node ${peer.node}")
        if (wasUp) note("the link to node ${peer.node} is down")
        peer.disconnect()
        if (peer.dials) peer.retryAt = clock() + settings.reconnectAfter
    }

    private fun dropStranger(stranger: Stranger, reason: String?) {
        if (reason != null) note("refused $reason")
        epoll.remove(stranger.fd)
        closeSocket(stranger.fd)
        strangers.remove(stranger.fd)
    }

    private fun closeSlowGreetings(now: Duration) {
        strangers.values.filter { now - it.since >= settings.helloWithin }.forEach { dropStranger(it, "a connection that didn't say who it is in time") }
        peers.values
            .filter { it.fd != null && it.phase != Phase.UP && now - it.since >= settings.helloWithin }
            .forEach { lose(it, "did not finish the greeting in time: closed the link to") }
    }

    private fun ByteArray.toNodeNumber() = foldIndexed(0L) { i, acc, byte -> acc or ((byte.toLong() and 0xff) shl (i * 8)) }

    private fun Long.toNodeBytes() = ByteArray(NODE_NUMBER_BYTES) { i -> (this shr (i * 8)).toByte() }
}
