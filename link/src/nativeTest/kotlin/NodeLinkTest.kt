@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.link

import io.github.dandidev.sshc.link.internal.Cipher
import io.github.dandidev.sshc.link.internal.GREETING_BYTES
import io.github.dandidev.sshc.link.internal.KEY_BYTES
import io.github.dandidev.sshc.link.internal.NONCE_BYTES
import io.github.dandidev.sshc.link.internal.Session
import io.github.dandidev.sshc.link.internal.acceptOrNull
import io.github.dandidev.sshc.link.internal.closeSocket
import io.github.dandidev.sshc.link.internal.encodeFrame
import io.github.dandidev.sshc.link.internal.listenOrNull
import io.github.dandidev.sshc.node.NodeId
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.send

private val LIMIT = 10.seconds
private val QUICK = LinkSettings(reconnectAfter = 50.milliseconds, helloWithin = 150.milliseconds)
private val KEY = ByteArray(KEY_BYTES) { it.toByte() }
private val OTHER_KEY = ByteArray(KEY_BYTES) { (it + 1).toByte() }

private fun packet(text: String) = text.encodeToByteArray()

private fun Long.toBytes() = ByteArray(8) { i -> (this shr (i * 8)).toByte() }

/** Links on loopback in one process: what is queued for another node arrives, and what a link must stand is refused. */
// Rounds that finish whatever a connection being made left, and the time a quiet link must not wake in.
private const val QUIET_ROUNDS = 3
private val QUIET = 200.milliseconds

class NodeLinkTest {
    private val start = TimeSource.Monotonic.markNow()
    private val clock = { start.elapsedNow() }
    private val ports = (1L..3L).associateWith { freePort() }
    private val links = mutableMapOf<Long, NodeLink>()
    private val received = mutableMapOf<Long, MutableList<Pair<Long, String>>>()
    private val notes = mutableListOf<String>()
    private val raws = mutableListOf<RawNode>()
    private val listeners = mutableListOf<Int>()

    @AfterTest
    fun close() {
        raws.forEach { it.close() }
        links.values.forEach { it.close() }
        listeners.forEach(::closeSocket)
    }

    private fun address(node: Long) = checkNotNull(NodeAddress.ofOrNull("127.0.0.1:${checkNotNull(ports[node])}"))

    private fun start(self: Long, settings: LinkSettings = QUICK, key: ByteArray = KEY): NodeLink {
        val peers = ports.keys.filter { it != self }.associateWith(::address)
        val link = assertNotNull(NodeLink.startOrNull(NodeId(self), address(self), peers.mapKeys { NodeId(it.key) }, key, clock, settings) { notes += "$self: $it" })
        links[self] = link
        received[self] = mutableListOf()
        return link
    }

    private fun stop(node: Long) {
        links.remove(node)?.close()
    }

    private fun raw(node: Long) = RawNode(checkNotNull(ports[node])).also { raws += it }

    // What the program does each round for every link, and waits on their descriptors, until [done] holds.
    private fun runUntil(what: String, whileWaiting: () -> Unit = {}, done: () -> Boolean) {
        val mark = TimeSource.Monotonic.markNow()
        while (!done()) {
            check(mark.elapsedNow() < LIMIT) { "took over $LIMIT: $what; notes: $notes" }
            whileWaiting()
            links.forEach { (self, link) ->
                link.flush()
                link.takeReceived().forEach { received.getValue(self) += it.from.number to it.bytes.decodeToString() }
            }
            val wait = links.values.minOfOrNull { it.timeUntilDue() } ?: Duration.INFINITE
            waitReadable(links.values.map { it.wakeFd }, minOf(wait, 50.milliseconds))
        }
    }

    private fun receivedBy(node: Long) = received.getValue(node)

    // Plays node [node] dialing node [target] by hand: sends its number, reads the other's, makes the session and
    // sends its proof, which is made with [key]. Returns the session, whatever the other end made of it.
    private fun greet(raw: RawNode, node: Long, target: Long, key: ByteArray = KEY): Session {
        val number = Cipher.randomBytes(NONCE_BYTES)
        raw.send(encodeFrame(node.toBytes() + number))
        runUntil("the other end's number and proof came", whileWaiting = { raw.pump() }) { raw.frames.size >= 2 }
        val session = Session.of(key, NodeId(node), NodeId(target), number, raw.frames[0], isDialer = true)
        if (key === KEY) assertNotNull(session.openOrNull(raw.frames[1]), "the link's proof was not sealed with the key")
        raw.send(encodeFrame(session.seal(ByteArray(0))))
        return session
    }

    private fun closes(raw: RawNode) = runUntil("the connection was closed", whileWaiting = { raw.pump() }) { raw.isClosed }

    @Test
    fun `a packet queued for another node arrives from the sender in both directions`() {
        val one = start(1)
        val two = start(2)
        one.queue(NodeId(2), packet("to two"))
        two.queue(NodeId(1), packet("to one"))
        runUntil("both arrived") { receivedBy(2).size == 1 && receivedBy(1).size == 1 }
        assertEquals(listOf(1L to "to two"), receivedBy(2))
        assertEquals(listOf(2L to "to one"), receivedBy(1))
    }

    @Test
    fun `packets queued before the connection is made arrive in order`() {
        val one = start(1)
        start(2)
        repeat(100) { one.queue(NodeId(2), packet("p$it")) }
        runUntil("all arrived") { receivedBy(2).size == 100 }
        assertEquals((0..<100).map { 1L to "p$it" }, receivedBy(2))
    }

    @Test
    fun `a packet of nothing arrives`() {
        val one = start(1)
        start(2)
        one.queue(NodeId(2), ByteArray(0))
        runUntil("it arrived") { receivedBy(2).size == 1 }
        assertEquals(listOf(1L to ""), receivedBy(2))
    }

    @Test
    fun `three nodes all reach each other`() {
        val nodes = listOf(1L, 2L, 3L)
        nodes.forEach { start(it) }
        for (from in nodes) for (to in nodes.filter { it != from }) links.getValue(from).queue(NodeId(to), packet("$from>$to"))
        runUntil("everyone heard from both others") { nodes.all { receivedBy(it).size == 2 } }
        for (to in nodes) assertEquals(nodes.filter { it != to }.map { "$it>$to" }.toSet(), receivedBy(to).map { it.second }.toSet())
    }

    @Test
    fun `nodes with different keys never get a link up and nothing arrives`() {
        val one = start(1)
        start(2, key = OTHER_KEY)
        one.queue(NodeId(2), packet("secret"))
        runUntil("a refusal was noted", done = { notes.any { "did not prove" in it } })
        assertTrue(receivedBy(2).isEmpty())
        assertTrue(notes.none { "is up" in it }, notes.toString())
    }

    @Test
    fun `what is on the wire is not the text`() {
        val two = start(2)
        val raw = raw(2)
        val session = greet(raw, 1, 2)
        two.queue(NodeId(1), packet("a secret text"))
        runUntil("the packet came", whileWaiting = { raw.pump() }) { raw.frames.size >= 3 }
        val sealed = raw.frames[2]
        assertFalse(sealed.decodeToString().contains("a secret text"))
        assertContentEquals(packet("a secret text"), session.openOrNull(sealed))
    }

    @Test
    fun `a packet that arrives in many pieces arrives whole`() {
        start(3)
        val raw = raw(3)
        val session = greet(raw, 1, 3)
        encodeFrame(session.seal(packet("in pieces"))).forEach { raw.send(byteArrayOf(it)) }
        runUntil("the packet arrived") { receivedBy(3).isNotEmpty() }
        assertEquals(listOf(1L to "in pieces"), receivedBy(3))
    }

    @Test
    fun `a packet that says it is too long closes the connection`() {
        start(3)
        val raw = raw(3)
        greet(raw, 1, 3)
        raw.send(byteArrayOf(-1, -1, -1, 0x7f))
        closes(raw)
        assertTrue(notes.any { "too long" in it }, notes.toString())
    }

    @Test
    fun `a packet that was changed on the way closes the connection and is not delivered`() {
        start(3)
        val raw = raw(3)
        val session = greet(raw, 1, 3)
        val sealed = session.seal(packet("tampered"))
        sealed[sealed.size - 1] = (sealed[sealed.size - 1].toInt() xor 1).toByte()
        raw.send(encodeFrame(sealed))
        closes(raw)
        assertTrue(receivedBy(3).isEmpty())
    }

    @Test
    fun `a packet that is sent twice is delivered once and then the connection is closed`() {
        start(3)
        val raw = raw(3)
        val session = greet(raw, 1, 3)
        val frame = encodeFrame(session.seal(packet("replayed")))
        raw.send(frame)
        raw.send(frame)
        closes(raw)
        assertEquals(listOf(1L to "replayed"), receivedBy(3))
    }

    @Test
    fun `a packet sealed in another connection is not delivered`() {
        start(3)
        val first = raw(3)
        val old = greet(first, 1, 3)
        old.seal(packet("skipped")) // so that its count is where the new connection's will be
        val sealedBefore = old.seal(packet("from the old connection"))
        val second = raw(3)
        greet(second, 1, 3)
        second.send(encodeFrame(sealedBefore))
        closes(second)
        assertTrue(receivedBy(3).isEmpty())
    }

    @Test
    fun `a connection that proves another key is closed`() {
        start(3)
        val raw = raw(3)
        greet(raw, 1, 3, key = OTHER_KEY)
        closes(raw)
        assertTrue(notes.any { "did not prove" in it }, notes.toString())
    }

    @Test
    fun `a connection that sends no proof and only packets is closed`() {
        start(3)
        val raw = raw(3)
        raw.send(encodeFrame(1L.toBytes() + Cipher.randomBytes(NONCE_BYTES)))
        runUntil("the link's answer came", whileWaiting = { raw.pump() }) { raw.frames.size >= 2 }
        raw.send(encodeFrame(packet("no proof, only text")))
        closes(raw)
        assertTrue(receivedBy(3).isEmpty())
    }

    @Test
    fun `a proof that carries something is refused`() {
        start(3)
        val raw = raw(3)
        val number = Cipher.randomBytes(NONCE_BYTES)
        raw.send(encodeFrame(1L.toBytes() + number))
        runUntil("the link's answer came", whileWaiting = { raw.pump() }) { raw.frames.size >= 2 }
        val session = Session.of(KEY, NodeId(1), NodeId(3), number, raw.frames[0], isDialer = true)
        raw.send(encodeFrame(session.seal(packet("not a proof"))))
        closes(raw)
        assertTrue(notes.any { "did not prove" in it }, notes.toString())
    }

    @Test
    fun `a connection that says it is a node that isn't in the cluster is closed`() {
        start(3)
        val raw = raw(3)
        raw.send(encodeFrame(9L.toBytes() + Cipher.randomBytes(NONCE_BYTES)))
        closes(raw)
        assertTrue(receivedBy(3).isEmpty())
    }

    @Test
    fun `a connection that says it is a node that this node dials is closed`() {
        start(2)
        val raw = raw(2)
        raw.send(encodeFrame(3L.toBytes() + Cipher.randomBytes(NONCE_BYTES)))
        closes(raw)
        assertTrue(receivedBy(2).isEmpty())
    }

    @Test
    fun `a greeting of the wrong size is closed`() {
        start(3)
        val raw = raw(3)
        raw.send(encodeFrame(1L.toBytes()))
        closes(raw)
    }

    @Test
    fun `a packet longer than a greeting is refused before the key is proved`() {
        start(3)
        val raw = raw(3)
        raw.send(encodeFrame(ByteArray(GREETING_BYTES + 1)))
        closes(raw)
        assertTrue(notes.any { "too long" in it }, notes.toString())
    }

    @Test
    fun `a packet longer than a greeting right behind the proof is delivered`() {
        start(3)
        val raw = raw(3)
        val number = Cipher.randomBytes(NONCE_BYTES)
        raw.send(encodeFrame(1L.toBytes() + number))
        runUntil("the link's answer came", whileWaiting = { raw.pump() }) { raw.frames.size >= 2 }
        val session = Session.of(KEY, NodeId(1), NodeId(3), number, raw.frames[0], isDialer = true)
        val text = "x".repeat(GREETING_BYTES * 4)
        raw.send(encodeFrame(session.seal(ByteArray(0))) + encodeFrame(session.seal(packet(text))))
        runUntil("the packet arrived") { receivedBy(3).isNotEmpty() }
        assertEquals(listOf(1L to text), receivedBy(3))
    }

    @Test
    fun `a node that answers a dial with a long packet instead of its number is closed`() {
        val listener = checkNotNull(listenOrNull(address(2)))
        listeners += listener
        val one = start(1)
        one.queue(NodeId(2), packet("hello"))
        var accepted = -1
        runUntil("the node dialed", whileWaiting = { if (accepted < 0) accepted = acceptOrNull(listener) ?: -1 }) { accepted >= 0 }
        val long = encodeFrame(ByteArray(GREETING_BYTES + 1))
        long.usePinned { check(send(accepted, it.addressOf(0), long.size.convert(), 0) == long.size.convert<Long>()) { "send failed" } }
        runUntil("the link was closed", done = { notes.any { "too long" in it } })
        closeSocket(accepted)
    }

    @Test
    fun `a greeting that is never proved does not close the link that is up`() {
        start(2)
        val old = raw(2)
        val oldSession = greet(old, 1, 2)
        val stranger = raw(2)
        stranger.send(encodeFrame(1L.toBytes() + Cipher.randomBytes(NONCE_BYTES)))
        runUntil("the link answered the stranger", whileWaiting = { stranger.pump(); old.pump() }) { stranger.frames.size >= 2 }
        assertFalse(old.isClosed)
        old.send(encodeFrame(oldSession.seal(packet("still here"))))
        runUntil("the old connection was heard", whileWaiting = { old.pump() }) { receivedBy(2).size == 1 }
        assertFalse(old.isClosed)
    }

    @Test
    fun `the oldest stranger is closed when there are more than the limit`() {
        val three = start(3, QUICK.copy(helloWithin = LIMIT, maxStrangers = 2))
        // One at a time, so that the link has accepted each before the next comes.
        val strangers = List(3) {
            raw(3).also {
                repeat(QUIET_ROUNDS) {
                    three.flush()
                    three.takeReceived()
                }
            }
        }
        runUntil("the oldest was closed", whileWaiting = { strangers.forEach { it.pump() } }) { strangers[0].isClosed }
        assertFalse(strangers[1].isClosed)
        assertFalse(strangers[2].isClosed)
        assertTrue(notes.any { "oldest of more strangers" in it }, notes.toString())
    }

    @Test
    fun `a new connection from a node replaces its old one`() {
        start(2)
        val old = raw(2)
        val oldSession = greet(old, 1, 2)
        old.send(encodeFrame(oldSession.seal(packet("old"))))
        runUntil("the old connection was heard") { receivedBy(2).size == 1 }
        val new = raw(2)
        val newSession = greet(new, 1, 2)
        new.send(encodeFrame(newSession.seal(packet("new"))))
        runUntil("the old connection was closed and the new one heard", whileWaiting = { old.pump() }) { old.isClosed && receivedBy(2).size == 2 }
        assertEquals(listOf(1L to "old", 1L to "new"), receivedBy(2))
    }

    @Test
    fun `a connection that doesn't say who it is in time is closed`() {
        start(3)
        val raw = raw(3)
        closes(raw)
    }

    @Test
    fun `a connection that says who it is and then goes silent is closed`() {
        start(3)
        val raw = raw(3)
        raw.send(encodeFrame(1L.toBytes() + Cipher.randomBytes(NONCE_BYTES)))
        runUntil("the link's answer came", whileWaiting = { raw.pump() }) { raw.frames.size >= 2 }
        closes(raw)
        assertTrue(notes.any { "did not finish the greeting" in it }, notes.toString())
    }

    @Test
    fun `a node that is dialed and never answers is given up on`() {
        listeners += checkNotNull(listenOrNull(address(2)))
        val one = start(1)
        one.queue(NodeId(2), packet("into the void"))
        runUntil("the greeting was given up", done = { notes.any { "did not finish the greeting" in it } })
    }

    @Test
    fun `a node that goes and comes back gets what was queued meanwhile`() {
        val one = start(1)
        start(2)
        one.queue(NodeId(2), packet("before"))
        runUntil("the first arrived") { receivedBy(2).size == 1 }
        stop(2)
        runUntil("the link was noticed to be down", done = { notes.any { it == "1: the link to node 2 is down" } })
        one.queue(NodeId(2), packet("meanwhile"))
        start(2)
        runUntil("the second arrived") { receivedBy(2).any { it.second == "meanwhile" } }
    }

    @Test
    fun `when a node takes nothing the oldest packets are dropped and the newest kept`() {
        val one = start(1, LinkSettings(reconnectAfter = 50.milliseconds, helloWithin = 1.seconds, maxQueuedBytes = 100))
        repeat(10) { one.queue(NodeId(2), packet("packet-${it.toString().padStart(2, '0')}-" + "x".repeat(10))) }
        one.flush()
        start(2)
        runUntil("the newest arrived") { receivedBy(2).any { it.second.startsWith("packet-09") } }
        val texts = receivedBy(2).map { it.second }
        assertFalse(texts.any { it.startsWith("packet-00") }, texts.toString())
        assertTrue(texts.size < 10, texts.toString())
        assertEquals(texts.sorted(), texts)
        assertTrue(notes.any { "oldest packets are dropped" in it })
    }

    @Test
    fun `a packet for a node that isn't in the cluster is dropped`() {
        val one = start(1)
        one.queue(NodeId(9), packet("nobody"))
        one.flush()
        assertTrue(receivedBy(1).isEmpty())
    }

    @Test
    fun `a packet that is too long to be sent is dropped`() {
        val one = start(1)
        start(2)
        one.queue(NodeId(2), ByteArray(NodeLink.MAX_PACKET_BYTES + 1))
        one.queue(NodeId(2), packet("after"))
        runUntil("the next arrived") { receivedBy(2).isNotEmpty() }
        assertEquals(listOf(1L to "after"), receivedBy(2))
    }

    @Test
    fun `a link that can't listen is none`() {
        start(1)
        val second = NodeLink.startOrNull(NodeId(1), address(1), emptyMap(), KEY, clock) { notes += it }
        assertNull(second)
        assertTrue(notes.any { "cannot listen" in it })
    }

    @Test
    fun `a key of the wrong size is no key`() {
        assertNull(NodeLink.startOrNull(NodeId(1), address(1), emptyMap(), ByteArray(5), clock) { notes += it })
        assertTrue(notes.any { "cluster key" in it })
    }

    @Test
    fun `a connection coming wakes the descriptor`() {
        val one = start(1)
        val two = start(2)
        one.flush() // dials node 2
        assertTrue(waitReadable(listOf(two.wakeFd), LIMIT), "node 2 was not woken by a connection")
    }

    @Test
    fun `a link that is up and has nothing to send lets the reactor sleep on both sides`() {
        val one = start(1)
        val two = start(2)
        one.queue(NodeId(2), packet("to two"))
        two.queue(NodeId(1), packet("to one"))
        runUntil("both arrived") { receivedBy(2).size == 1 && receivedBy(1).size == 1 }
        // A round more for each, as the program makes them, so that whatever was left of the exchange is done.
        repeat(QUIET_ROUNDS) {
            links.values.forEach { link ->
                link.flush()
                link.takeReceived()
            }
        }
        assertFalse(waitReadable(listOf(one.wakeFd), QUIET), "node 1, which dialed, keeps waking with nothing to do")
        assertFalse(waitReadable(listOf(two.wakeFd), QUIET), "node 2, which was dialed, keeps waking with nothing to do")
    }

    @Test
    fun `nothing is due on a node that dials no one and has no stranger`() {
        assertEquals(Duration.INFINITE, start(3).timeUntilDue())
    }

    @Test
    fun `no line of the log holds the key`() {
        val one = start(1)
        start(2, key = OTHER_KEY)
        one.queue(NodeId(2), packet("x"))
        runUntil("a refusal was noted", done = { notes.any { "did not prove" in it } })
        val keyText = KEY.decodeToString()
        assertTrue(notes.none { keyText in it })
    }
}
