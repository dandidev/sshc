package io.github.dandidev.sshc.link

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val LIMIT = 10.seconds
private val QUICK = LinkSettings(reconnectAfter = 50.milliseconds, helloWithin = 150.milliseconds)

private fun packet(text: String) = text.encodeToByteArray()

/** Links on loopback in one process: what is queued for another node arrives, and what a link must stand is refused. */
class NodeLinkTest {
    private val start = TimeSource.Monotonic.markNow()
    private val clock = { start.elapsedNow() }
    private val ports = (1L..3L).associateWith { freePort() }
    private val links = mutableMapOf<Long, NodeLink>()
    private val received = mutableMapOf<Long, MutableList<Pair<Long, String>>>()
    private val notes = mutableListOf<String>()
    private val raws = mutableListOf<RawNode>()

    @AfterTest
    fun close() {
        raws.forEach { it.close() }
        links.values.forEach { it.close() }
    }

    private fun address(node: Long) = NodeAddress("127.0.0.1", checkNotNull(ports[node]))

    private fun start(self: Long, settings: LinkSettings = QUICK): NodeLink {
        val peers = ports.keys.filter { it != self }.associateWith(::address)
        val link = assertNotNull(NodeLink.startOrNull(self, address(self), peers, clock, settings) { notes += "$self: $it" })
        links[self] = link
        received[self] = mutableListOf()
        return link
    }

    private fun stop(node: Long) {
        links.remove(node)?.close()
    }

    // What the program does each round for every link, and waits on their descriptors, until [done] holds.
    private fun runUntil(what: String, whileWaiting: () -> Unit = {}, done: () -> Boolean) {
        val mark = TimeSource.Monotonic.markNow()
        while (!done()) {
            check(mark.elapsedNow() < LIMIT) { "took over $LIMIT: $what; notes: $notes" }
            whileWaiting()
            links.forEach { (self, link) ->
                link.flush()
                link.takeReceived().forEach { received.getValue(self) += it.from to it.bytes.decodeToString() }
            }
            val wait = links.values.minOfOrNull { it.timeUntilDue() } ?: Duration.INFINITE
            waitReadable(links.values.map { it.wakeFd }, minOf(wait, 50.milliseconds))
        }
    }

    private fun receivedBy(node: Long) = received.getValue(node)

    @Test
    fun `a packet queued for another node arrives from the sender in both directions`() {
        val one = start(1)
        val two = start(2)
        one.queue(2, packet("to two"))
        two.queue(1, packet("to one"))
        runUntil("both arrived") { receivedBy(2).size == 1 && receivedBy(1).size == 1 }
        assertEquals(listOf(1L to "to two"), receivedBy(2))
        assertEquals(listOf(2L to "to one"), receivedBy(1))
    }

    @Test
    fun `packets queued before the connection is made arrive in order`() {
        val one = start(1)
        start(2)
        repeat(100) { one.queue(2, packet("p$it")) }
        runUntil("all arrived") { receivedBy(2).size == 100 }
        assertEquals((0..<100).map { 1L to "p$it" }, receivedBy(2))
    }

    @Test
    fun `three nodes all reach each other`() {
        val nodes = listOf(1L, 2L, 3L)
        nodes.forEach { start(it) }
        for (from in nodes) for (to in nodes.filter { it != from }) links.getValue(from).queue(to, packet("$from>$to"))
        runUntil("everyone heard from both others") { nodes.all { receivedBy(it).size == 2 } }
        for (to in nodes) assertEquals(nodes.filter { it != to }.map { "$it>$to" }.toSet(), receivedBy(to).map { it.second }.toSet())
    }

    @Test
    fun `a packet that arrives in many pieces arrives whole`() {
        start(3)
        val raw = RawNode(checkNotNull(ports[3])).also { raws += it }
        val wire = hello(1) + frame(packet("in pieces"))
        wire.forEach { raw.send(byteArrayOf(it)) }
        runUntil("the packet arrived") { receivedBy(3).isNotEmpty() }
        assertEquals(listOf(1L to "in pieces"), receivedBy(3))
    }

    @Test
    fun `a packet that says it is too long closes the connection`() {
        start(3)
        val raw = RawNode(checkNotNull(ports[3])).also { raws += it }
        raw.send(hello(1) + byteArrayOf(-1, -1, -1, 0x7f))
        var closed = false
        runUntil("the connection was closed", whileWaiting = { closed = closed || raw.hasBeenClosed(1.milliseconds) }) { closed }
        assertTrue(notes.any { "too long" in it }, notes.toString())
    }

    @Test
    fun `a connection that says it is a node that isn't in the cluster is closed`() {
        start(3)
        val raw = RawNode(checkNotNull(ports[3])).also { raws += it }
        raw.send(hello(9))
        var closed = false
        runUntil("closed", whileWaiting = { closed = closed || raw.hasBeenClosed(1.milliseconds) }) { closed }
        assertTrue(receivedBy(3).isEmpty())
    }

    @Test
    fun `a connection that says it is a node that this node dials is closed`() {
        start(2)
        val raw = RawNode(checkNotNull(ports[2])).also { raws += it }
        raw.send(hello(3) + frame(packet("let me in")))
        var closed = false
        runUntil("closed", whileWaiting = { closed = closed || raw.hasBeenClosed(1.milliseconds) }) { closed }
        assertTrue(receivedBy(2).isEmpty())
    }

    @Test
    fun `a new connection from a node replaces its old one`() {
        start(2)
        val old = RawNode(checkNotNull(ports[2])).also { raws += it }
        old.send(hello(1) + frame(packet("old")))
        runUntil("the old connection was heard") { receivedBy(2).size == 1 }
        val new = RawNode(checkNotNull(ports[2])).also { raws += it }
        new.send(hello(1) + frame(packet("new")))
        var oldClosed = false
        runUntil("the old connection was closed", whileWaiting = { oldClosed = oldClosed || old.hasBeenClosed(1.milliseconds) }) { oldClosed && receivedBy(2).size == 2 }
        assertEquals(listOf(1L to "old", 1L to "new"), receivedBy(2))
    }

    @Test
    fun `a connection that doesn't say who it is in time is closed`() {
        start(3)
        val raw = RawNode(checkNotNull(ports[3])).also { raws += it }
        var closed = false
        runUntil("closed", whileWaiting = { closed = closed || raw.hasBeenClosed(1.milliseconds) }) { closed }
    }

    @Test
    fun `a node that goes and comes back gets what was queued meanwhile`() {
        val one = start(1)
        start(2)
        one.queue(2, packet("before"))
        runUntil("the first arrived") { receivedBy(2).size == 1 }
        stop(2)
        runUntil("the link was noticed to be down", done = { notes.any { it == "1: the link to node 2 is down" } })
        one.queue(2, packet("meanwhile"))
        start(2)
        runUntil("the second arrived") { receivedBy(2).any { it.second == "meanwhile" } }
    }

    @Test
    fun `when a node takes nothing the oldest packets are dropped and the newest kept`() {
        val one = start(1, LinkSettings(reconnectAfter = 50.milliseconds, helloWithin = 1.seconds, maxQueuedBytes = 100))
        repeat(10) { one.queue(2, packet("packet-${it.toString().padStart(2, '0')}-" + "x".repeat(10))) }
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
        one.queue(9, packet("nobody"))
        one.flush()
        assertTrue(receivedBy(1).isEmpty())
    }

    @Test
    fun `a link that can't listen is none`() {
        start(1)
        val second = NodeLink.startOrNull(1, address(1), emptyMap(), clock) { notes += it }
        assertNull(second)
        assertTrue(notes.any { "cannot listen" in it })
    }

    @Test
    fun `a connection coming wakes the descriptor`() {
        val one = start(1)
        val two = start(2)
        one.flush() // dials node 2
        assertTrue(waitReadable(listOf(two.wakeFd), LIMIT), "node 2 was not woken by a connection")
    }

    @Test
    fun `nothing is due on a node that dials no one and has no stranger`() {
        assertEquals(Duration.INFINITE, start(3).timeUntilDue())
    }

    private fun hello(node: Long) = frame(ByteArray(8) { i -> (node shr (i * 8)).toByte() })

    private fun frame(bytes: ByteArray) = byteArrayOf(bytes.size.toByte(), (bytes.size shr 8).toByte(), 0, 0) + bytes
}
