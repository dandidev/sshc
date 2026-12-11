@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Fingerprint
import io.github.dandidev.sshc.club.Nick
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.findFreePort
import io.github.dandidev.sshc.node.NodeId
import io.github.dandidev.sshc.text.Text
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.system

private val KEY = ByteArray(32) { it.toByte() }
private val STEP = 5.milliseconds

/** The node of a cluster as the program starts it from a configuration: two of them, over real links and files, on a clock the test moves. */
class ClusterNodeTest {
    private val directory = temporaryDirectory()
    private val ports = mapOf(1L to findFreePort(), 2L to findFreePort())
    private val notes = mutableListOf<String>()
    private val started = mutableListOf<ClusterNode>()
    private var now = Duration.ZERO

    @AfterTest
    fun clean() {
        started.forEach { it.close() }
        system("rm -rf '$directory'")
    }

    private val cluster = assertNotNull(
        ClusterConfig.parseOrNull(
            "node.1=127.0.0.1:${ports.getValue(1)}\nnode.2=127.0.0.1:${ports.getValue(2)}",
            note = { notes += it },
        ),
    )

    private fun config(node: Long, logDirectory: String = "$directory/raft$node"): NodeConfig {
        val text = "node=$node\nkey-file=key\nlog-dir=$logDirectory"
        return assertNotNull(NodeConfig.parseOrNull(text, readFile = { KEY }, note = { notes += it }))
    }

    private fun start(node: Long, logDirectory: String = "$directory/raft$node", run: Long = node * 11): ClusterNode? =
        ClusterNode.startOrNull(cluster, config(node, logDirectory), run, clock = { now }, note = { notes += it })?.also { started += it }

    private fun nick(name: String) = checkNotNull(Nick.ofOrNull(Text.of(name), '*'))

    private fun join(node: Long, name: String) =
        ClubCommand.Join(Presence(NodeId(node), node * 11, 1), Fingerprint("SHA256:$name", name), nick(name), NickColor.GREEN)

    @Test
    fun `a node that is none of the cluster's members is not started`() {
        assertNull(start(3))
        assertTrue(notes.single().contains("node 3 is none of the members"), "$notes")
    }

    @Test
    fun `a node knows its number and gives a descriptor to wake the reactor on`() {
        val node = assertNotNull(start(1))
        assertEquals(NodeId(1), node.node)
        assertEquals(1, node.wakeFds.size)
        assertTrue(node.wakeFds.single() >= 0)
    }

    @Test
    fun `two nodes started from their configurations share one club`() {
        val first = assertNotNull(start(1))
        val second = assertNotNull(start(2))
        first.club.apply(join(1, "alice"))
        second.club.apply(join(2, "bob"))
        val heardByAlice = mutableListOf<ClubEvent>()
        val end = now + 30.seconds
        while (heardByAlice.none { it is ClubEvent.Joined }) {
            check(now < end) { "bob never reached alice; notes: $notes" }
            now += STEP
            first.advance()
            second.advance()
            heardByAlice += first.club.takeEvents()[Presence(NodeId(1), 11, 1)].orEmpty()
            second.club.takeEvents()
            platform.posix.usleep(1000u)
        }
        assertTrue(heardByAlice.any { it is ClubEvent.Welcome })
    }

    @Test
    fun `a node does not start when its address is taken`() {
        assertNotNull(start(1))
        assertNull(start(1, logDirectory = "$directory/other"))
        assertTrue(notes.any { it.startsWith("link: ") }, "$notes")
    }

    @Test
    fun `a node does not start when its Raft log can't be used and tells where`() {
        val logDirectory = "$directory/damaged"
        system("mkdir -p '$logDirectory'")
        system("echo not a state > '$logDirectory/state'")
        assertNull(start(1, logDirectory))
        assertTrue(notes.any { "can't be used" in it && logDirectory in it }, "$notes")
    }
}
