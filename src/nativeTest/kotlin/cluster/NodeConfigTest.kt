package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.link.NodeLink
import io.github.dandidev.sshc.node.NodeId
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The node config: what a good one gives, and that every wrong one is turned down with the reason. */
class NodeConfigTest {
    private val key = ByteArray(NodeLink.KEY_BYTES) { it.toByte() }
    private val notes = mutableListOf<String>()
    private val good = """
        # node 1 of three
        node=1

        key-file=cluster.key
        log-dir=raft1
    """.trimIndent()

    private fun parse(text: String, file: ByteArray? = key) =
        NodeConfig.parseOrNull(text, readFile = { if (it == "cluster.key") file else null }, note = { notes += it })

    private fun assertTurnedDown(text: String, reason: String, file: ByteArray? = key) {
        notes.clear()
        assertNull(parse(text, file))
        assertTrue(notes.single().startsWith("node config: ") && notes.single().contains(reason), "$reason not in $notes")
    }

    private fun without(name: String) = good.lines().filterNot { it.startsWith(name) }.joinToString("\n")

    @Test
    fun `a good file gives the node number the key and the log directory`() {
        val config = assertNotNull(parse(good))
        assertEquals(NodeId(1), config.node)
        assertContentEquals(key, config.clusterKey)
        assertEquals("raft1", config.logDirectory)
        assertTrue(notes.isEmpty())
    }

    @Test
    fun `a file without the snapshot numbers takes one every 5000 entries and keeps 1000`() {
        val config = assertNotNull(parse(good))
        assertEquals(5_000L, config.snapshotEvery)
        assertEquals(1_000L, config.snapshotKeep)
    }

    @Test
    fun `the snapshot numbers are read and taken at the ends of their ranges`() {
        val config = assertNotNull(parse("$good\nsnapshot-every=200\nsnapshot-keep=50"))
        assertEquals(200L, config.snapshotEvery)
        assertEquals(50L, config.snapshotKeep)
        assertNotNull(parse("$good\nsnapshot-every=10\nsnapshot-keep=1"))
        assertNotNull(parse("$good\nsnapshot-every=1000000\nsnapshot-keep=1000000"))
    }

    @Test
    fun `a snapshot number that is not a number or out of its range is turned down`() {
        for (value in listOf("many", "9", "1000001", "1e4")) assertTurnedDown("$good\nsnapshot-every=$value", "snapshot-every must be")
        for (value in listOf("some", "0", "1000001")) assertTurnedDown("$good\nsnapshot-keep=$value", "snapshot-keep must be")
    }

    @Test
    fun `a file without a name it needs is turned down`() {
        assertTurnedDown(without("node="), "node must be")
        assertTurnedDown(without("key-file="), "key-file is missing")
        assertTurnedDown(without("log-dir="), "log-dir is missing")
    }

    @Test
    fun `a node number that is wrong is turned down`() {
        assertTurnedDown(good.replace("node=1", "node=0"), "node must be")
        assertTurnedDown(good.replace("node=1", "node=one"), "node must be")
    }

    @Test
    fun `an unknown name and a name given twice are turned down`() {
        assertTurnedDown("$good\nport=1", "unknown name port")
        assertTurnedDown("$good\nlisten=127.0.0.1:7001", "unknown name listen")
        assertTurnedDown("$good\nheartbeat=20ms", "unknown name heartbeat")
        assertTurnedDown("$good\nnode=2", "node is given twice")
    }

    @Test
    fun `a key file that can't be read or has the wrong size is turned down`() {
        assertTurnedDown(good, "can't be read", file = null)
        assertTurnedDown(good, "must hold ${NodeLink.KEY_BYTES} bytes, not 31", file = ByteArray(NodeLink.KEY_BYTES - 1))
        assertTurnedDown(good, "must hold ${NodeLink.KEY_BYTES} bytes, not 33", file = ByteArray(NodeLink.KEY_BYTES + 1))
    }

    @Test
    fun `a snapshot number out of its range is turned down with the range`() {
        assertTurnedDown("$good\nsnapshot-every=9", "snapshot-every must be a number from 10 to 1000000")
        assertTurnedDown("$good\nsnapshot-keep=0", "snapshot-keep must be a number from 1 to 1000000")
    }
}
