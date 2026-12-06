package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.link.NodeLink
import io.github.dandidev.sshc.link.NodeAddress
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The cluster file: what a good one gives, and that every wrong one is turned down with the reason. */
class ClusterConfigTest {
    private val key = ByteArray(NodeLink.KEY_BYTES) { it.toByte() }
    private val notes = mutableListOf<String>()
    private val good = """
        # node 1 of three
        node=1
        listen=127.0.0.1:7001
        peer.2=127.0.0.1:7002
        peer.3 = 10.0.0.3:7003

        key-file=cluster.key
        log-dir=raft1
    """.trimIndent()

    private fun parse(text: String, file: ByteArray? = key) =
        ClusterConfig.parseOrNull(text, readFile = { if (it == "cluster.key") file else null }, note = { notes += it })

    private fun assertTurnedDown(text: String, reason: String, file: ByteArray? = key) {
        assertNull(parse(text, file))
        assertTrue(notes.single().contains(reason), "$reason not in $notes")
    }

    private fun without(name: String) = good.lines().filterNot { it.startsWith(name) }.joinToString("\n")

    @Test
    fun `a good file gives the node and its peers and the key`() {
        val config = assertNotNull(parse(good))
        assertEquals(1, config.node)
        assertEquals(NodeAddress("127.0.0.1", 7001), config.listenOn)
        assertEquals(mapOf(2L to NodeAddress("127.0.0.1", 7002), 3L to NodeAddress("10.0.0.3", 7003)), config.peers)
        assertContentEquals(key, config.clusterKey)
        assertEquals("raft1", config.logDirectory)
        assertTrue(notes.isEmpty())
    }

    @Test
    fun `a file without a name it needs is turned down`() {
        assertTurnedDown(without("node="), "node must be")
        notes.clear()
        assertTurnedDown(without("listen="), "listen must be")
        notes.clear()
        assertTurnedDown(without("key-file="), "key-file is missing")
        notes.clear()
        assertTurnedDown(without("log-dir="), "log-dir is missing")
        notes.clear()
        assertTurnedDown(without("peer."), "no peer")
    }

    @Test
    fun `a number or an address that is wrong is turned down`() {
        assertTurnedDown(good.replace("node=1", "node=0"), "node must be")
        notes.clear()
        assertTurnedDown(good.replace("node=1", "node=one"), "node must be")
        notes.clear()
        assertTurnedDown(good.replace("127.0.0.1:7001", "localhost:7001"), "listen must be")
        notes.clear()
        assertTurnedDown(good.replace("127.0.0.1:7001", "127.0.0.1:0"), "listen must be")
        notes.clear()
        assertTurnedDown(good.replace("127.0.0.1:7001", "127.0.0.1:65536"), "listen must be")
        notes.clear()
        assertTurnedDown(good.replace("127.0.0.1:7001", "127.0.0.256:7001"), "listen must be")
        notes.clear()
        assertTurnedDown(good.replace("peer.2=127.0.0.1:7002", "peer.2=127.0.0:7002"), "peer.2 must be")
        notes.clear()
        assertTurnedDown(good.replace("peer.2", "peer.x"), "unknown name peer.x")
    }

    @Test
    fun `a peer that is this node is turned down`() {
        assertTurnedDown(good.replace("peer.2", "peer.1"), "peer.1 is this node")
    }

    @Test
    fun `an unknown name and a line that is no name and value are turned down`() {
        assertTurnedDown("$good\nport=1", "unknown name port")
        notes.clear()
        assertTurnedDown("$good\nnonsense", "not name=value")
        notes.clear()
        assertTurnedDown("$good\n=5", "not name=value")
    }

    @Test
    fun `a name given twice is turned down`() {
        assertTurnedDown("$good\nnode=2", "node is given twice")
    }

    @Test
    fun `a key file that can't be read or has the wrong size is turned down`() {
        assertTurnedDown(good, "can't be read", file = null)
        notes.clear()
        assertTurnedDown(good, "must hold ${NodeLink.KEY_BYTES} bytes, not 31", file = ByteArray(NodeLink.KEY_BYTES - 1))
        notes.clear()
        assertTurnedDown(good, "must hold ${NodeLink.KEY_BYTES} bytes, not 33", file = ByteArray(NodeLink.KEY_BYTES + 1))
    }
}
