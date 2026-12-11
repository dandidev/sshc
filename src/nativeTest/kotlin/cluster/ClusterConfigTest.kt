package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.link.NodeAddress
import io.github.dandidev.sshc.node.NodeId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The cluster config: what a good one gives, and that every wrong one is turned down with the reason. */
class ClusterConfigTest {
    private val notes = mutableListOf<String>()
    private val good = """
        # a cluster of three
        node.1=127.0.0.1:7001
        node.2=127.0.0.1:7002
        node.3 = 10.0.0.3:7003
    """.trimIndent()

    private fun parse(text: String) = ClusterConfig.parseOrNull(text, note = { notes += it })

    private fun assertTurnedDown(text: String, reason: String) {
        notes.clear()
        assertNull(parse(text))
        assertTrue(notes.single().startsWith("cluster config: ") && notes.single().contains(reason), "$reason not in $notes")
    }

    private fun address(text: String) = checkNotNull(NodeAddress.ofOrNull(text))

    @Test
    fun `a good file gives the members by number with their addresses`() {
        val config = assertNotNull(parse(good))
        assertEquals(
            mapOf(NodeId(1) to address("127.0.0.1:7001"), NodeId(2) to address("127.0.0.1:7002"), NodeId(3) to address("10.0.0.3:7003")),
            config.members,
        )
        assertTrue(notes.isEmpty())
    }

    @Test
    fun `a file without heartbeat and silence gives the defaults`() {
        val config = assertNotNull(parse(good))
        assertEquals(50.milliseconds, config.heartbeat)
        assertEquals(10.seconds, config.silence)
    }

    @Test
    fun `heartbeat and silence are read as times`() {
        val config = assertNotNull(parse("$good\nheartbeat=20ms\nsilence=1m"))
        assertEquals(20.milliseconds, config.heartbeat)
        assertEquals(1.minutes, config.silence)
    }

    @Test
    fun `heartbeat and silence at the ends of their ranges are taken`() {
        assertNotNull(parse("$good\nheartbeat=10ms\nsilence=2s"))
        assertNotNull(parse("$good\nheartbeat=500ms\nsilence=10m"))
    }

    @Test
    fun `a heartbeat or a silence that is not a time or out of its range is turned down`() {
        for (value in listOf("fast", "50", "9ms", "501ms")) assertTurnedDown("$good\nheartbeat=$value", "heartbeat must be")
        for (value in listOf("long", "10", "1999ms", "11m")) assertTurnedDown("$good\nsilence=$value", "silence must be")
    }

    @Test
    fun `fewer than two members are turned down`() {
        assertTurnedDown("node.1=127.0.0.1:7001", "at least 2")
        assertTurnedDown("heartbeat=50ms", "at least 2")
    }

    @Test
    fun `an address or a number that is wrong is turned down`() {
        assertTurnedDown(good.replace("127.0.0.1:7001", "localhost:7001"), "node.1 must be")
        assertTurnedDown(good.replace("127.0.0.1:7001", "127.0.0.1:0"), "node.1 must be")
        assertTurnedDown(good.replace("127.0.0.1:7001", "127.0.0.1:65536"), "node.1 must be")
        assertTurnedDown(good.replace("127.0.0.1:7001", "127.0.0.256:7001"), "node.1 must be")
        assertTurnedDown(good.replace("node.2", "node.x"), "unknown name node.x")
        assertTurnedDown(good.replace("node.2", "node.0"), "unknown name node.0")
    }

    @Test
    fun `an unknown name and a name given twice are turned down`() {
        assertTurnedDown("$good\nport=1", "unknown name port")
        assertTurnedDown("$good\nkey-file=key", "unknown name key-file")
        assertTurnedDown("$good\nheartbeat=20ms\nheartbeat=30ms", "heartbeat is given twice")
    }

    @Test
    fun `a time out of its range is turned down with the range`() {
        assertTurnedDown("$good\nheartbeat=1s", "heartbeat must be a time from 10ms to 500ms, as 50ms")
        assertTurnedDown("$good\nsilence=1s", "silence must be a time from 2s to 10m, as 10s")
    }
}
