package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.DelayedClub
import io.github.dandidev.sshc.FakeClient
import io.github.dandidev.sshc.FakeSshServer
import io.github.dandidev.sshc.NODE
import io.github.dandidev.sshc.RUN
import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.node.NodeId
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.takeLogged
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration

private const val LOST = "* lost contact with the club, please connect again"

/** The visits on a node that the cluster took for gone, when the node learns it. */
class NodeLostVisitTest {
    private val ssh = FakeSshServer()
    private val club = DelayedClub()
    private val house = Clubhouse(ssh, club, FloodGuard(clock = { Duration.ZERO }), clock = { Duration.ZERO }, node = NODE, run = RUN)

    @BeforeTest
    fun emptyTheLog() {
        takeLogged()
    }

    private fun joined(name: String): FakeClient = ssh.client(name).also {
        house.handle(it.connected)
        answer()
        it.takeSentText()
    }

    private fun answer() {
        club.answer()
        house.deliver()
    }

    private fun lost(node: NodeId) {
        club.apply(ClubCommand.NodeLost(node))
        answer()
    }

    @Test
    fun `everyone on the node is told the club is lost and is closed and logged`() {
        val alice = joined("alice")
        val bob = joined("bob")
        takeLogged()
        lost(NODE)
        for (client in listOf(alice, bob)) {
            assertTrue(LOST in client.takeSentText())
            assertTrue(client.isClosed)
        }
        val logged = takeLogged()
        assertEquals(2, logged.count { it.endsWith("dropped, the cluster took this node for gone") }, "$logged")
    }

    @Test
    fun `the club is not told that those it removed leave`() {
        joined("alice")
        val before = club.given.size
        lost(NODE)
        assertEquals(listOf<ClubCommand>(ClubCommand.NodeLost(NODE)), club.given.drop(before))
    }

    @Test
    fun `another node lost changes nothing here`() {
        val alice = joined("alice")
        lost(NodeId(NODE.number + 1))
        assertFalse(alice.isClosed)
        assertEquals("", alice.takeSentText())
    }
}
