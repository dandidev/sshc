package io.github.dandidev.sshc.link.internal

import io.github.dandidev.sshc.link.LinkSettings
import io.github.dandidev.sshc.link.NodeAddress
import io.github.dandidev.sshc.link.NodeLink
import io.github.dandidev.sshc.link.Received
import kotlin.time.Duration

private const val ACCEPTS_PER_CALL = 16

/**
 * A connection that has been accepted and hasn't proved the cluster's key, and may not be open for long. Once it has
 * said which node it is, it has been answered, and its [session] and the [claimed] node are kept until its proof comes:
 * nothing of what it says is taken for true before that.
 */
private class Stranger(val fd: Int, val since: Duration) {
    val reader = FrameReader(UNPROVEN_FRAMES)
    var claimed: Peer? = null
    var session: Session? = null
}

/**
 * The link over TCP: a listening socket, a [Peer] for each other node and the strangers not yet greeted, all under one
 * epoll. A connection begins with the dialer's number and a number it draws; the other end answers with one of its own,
 * both make the keys of the [Session] from them and [clusterKey], and each sends a sealed empty packet as its proof.
 * A connection that was dialed to this node is a stranger until its proof is opened, and only then does it take the
 * place of the old connection of that node. Reactor thread only.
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
            note("cannot listen for the other nodes on $listenOn")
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
        if (peer.enqueue(bytes, settings.maxQueuedBytes)) {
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
            peer.disconnect(retryAt = Duration.INFINITE)
        }
        strangers.values.forEach {
            it.session?.wipe()
            closeSocket(it.fd)
        }
        if (listening >= 0) closeSocket(listening)
        epoll.close()
        Cipher.wipe(clusterKey)
    }

    private fun startDialing(peer: Peer, now: Duration) {
        val fd = startConnectingOrNull(peer.address)
        if (fd == null) {
            peer.dialAgainAt(now + settings.reconnectAfter)
            return
        }
        peer.dial(fd, now)
        peerByFd[fd] = peer
        epoll.add(fd, forWriting = peer.watchesWriting)
    }

    private fun write(peer: Peer) {
        if (peer.hasToWrite && !peer.write()) {
            lose(peer, "cannot write to")
            return
        }
        val wants = peer.hasToWrite
        if (wants != peer.watchesWriting) {
            epoll.change(checkNotNull(peer.fd), wants)
            peer.watchWriting(wants)
        }
    }

    private fun acceptStrangers(now: Duration) {
        repeat(ACCEPTS_PER_CALL) {
            val fd = acceptOrNull(listening) ?: return
            strangers[fd] = Stranger(fd, now)
            epoll.add(fd)
            while (strangers.size > settings.maxStrangers) {
                dropStranger(strangers.values.minBy { it.since }, "a connection, the oldest of more strangers than ${settings.maxStrangers}")
            }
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
        var rest = frames
        if (stranger.session == null) {
            if (!greet(stranger, frames.first())) return
            rest = frames.drop(1)
        }
        val session = checkNotNull(stranger.session)
        val peer = checkNotNull(stranger.claimed)
        val proof = rest.firstOrNull() ?: return
        val opened = session.openOrNull(proof)
        if (opened == null || opened.isNotEmpty()) {
            dropStranger(stranger, "a connection that did not prove the cluster's key, as node ${peer.node}")
            return
        }
        strangers.remove(stranger.fd)
        peer.fd?.let { lose(peer, null) }
        peer.accept(stranger.fd, now, stranger.reader, session)
        peerByFd[stranger.fd] = peer
        note("the link to node ${peer.node} is up")
        takeFrames(peer, rest.drop(1), received)
    }

    // Answers the [greeting] of [stranger] if it says it is a node that dials this one; returns false, the stranger
    // closed, if not, or if the socket doesn't take the answer at once.
    private fun greet(stranger: Stranger, greeting: ByteArray): Boolean {
        val node = if (greeting.size == GREETING_BYTES) greeting.copyOf(NODE_NUMBER_BYTES).toNodeNumber() else null
        val peer = node?.let { peers[it] }
        if (node == null || peer == null || node >= self) {
            dropStranger(stranger, "a connection that said it was ${node ?: "no node"}, which doesn't dial this node")
            return false
        }
        val dialerNumber = greeting.copyOfRange(NODE_NUMBER_BYTES, GREETING_BYTES)
        val ownNumber = Cipher.randomBytes(NONCE_BYTES)
        val session = Session.of(clusterKey, node, self, dialerNumber, ownNumber, isDialer = false)
        val answer = encodeFrame(ownNumber) + encodeFrame(session.seal(ByteArray(0)))
        if (writeTo(stranger.fd, answer, 0) != answer.size) {
            session.wipe()
            dropStranger(stranger, "a connection that didn't take the answer to its greeting")
            return false
        }
        stranger.claimed = peer
        stranger.session = session
        return true
    }

    private fun readPeer(peer: Peer, ready: Readiness, now: Duration, received: MutableList<Received>) {
        val fd = checkNotNull(peer.fd)
        if (peer.phase == Phase.CONNECTING) {
            if (!ready.isWritable && !ready.hasFailed) return
            if (!isConnected(fd)) {
                lose(peer, null)
                return
            }
            val ownNumber = Cipher.randomBytes(NONCE_BYTES)
            peer.sendNumber(ownNumber, encodeFrame(self.toNodeBytes() + ownNumber), now)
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
        peer.takeKeys(session, encodeFrame(session.seal(ByteArray(0))))
    }

    private fun takeProof(peer: Peer, proof: ByteArray) {
        val opened = checkNotNull(peer.session).openOrNull(proof)
        if (opened == null || opened.isNotEmpty()) {
            lose(peer, "did not prove the cluster's key: closed the link to")
            return
        }
        peer.prove()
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
        peer.disconnect(retryAt = clock() + settings.reconnectAfter)
    }

    private fun dropStranger(stranger: Stranger, reason: String?) {
        stranger.session?.wipe()
        if (reason != null) note("refused $reason")
        epoll.remove(stranger.fd)
        closeSocket(stranger.fd)
        strangers.remove(stranger.fd)
    }

    private fun closeSlowGreetings(now: Duration) {
        strangers.values.filter { now - it.since >= settings.helloWithin }.forEach {
            dropStranger(it, if (it.session == null) "a connection that didn't say who it is in time" else "a connection that did not finish the greeting in time")
        }
        peers.values
            .filter { it.fd != null && it.phase != Phase.UP && now - it.since >= settings.helloWithin }
            .forEach { lose(it, "did not finish the greeting in time: closed the link to") }
    }

    private fun ByteArray.toNodeNumber() = foldIndexed(0L) { i, acc, byte -> acc or ((byte.toLong() and 0xff) shl (i * 8)) }

    private fun Long.toNodeBytes() = ByteArray(NODE_NUMBER_BYTES) { i -> (this shr (i * 8)).toByte() }
}
