package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Fingerprint
import io.github.dandidev.sshc.club.JoinRefusal
import io.github.dandidev.sshc.club.Nick
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.node.NodeId
import io.github.dandidev.sshc.text.Text
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Three nodes that take a snapshot of the club every 10 entries and keep 5 before it. */
class ReplicatedSnapshotTest {
    private val cluster = TestCluster(snapshotEvery = 10, snapshotKeep = 5)
    private val seen = mutableMapOf<Presence, MutableList<ClubEvent>>()

    @AfterTest
    fun close() {
        cluster.close()
    }

    private fun startWithLeader(): Long {
        cluster.startAll()
        cluster.runUntil("a leader") { cluster.leaderOrNull() != null }
        return assertNotNull(cluster.leaderOrNull())
    }

    private fun presence(node: Long, number: Long) = Presence(NodeId(node), cluster.run(node), number)

    private fun join(presence: Presence, name: String, key: String = name) = ClubCommand.Join(
        presence, Fingerprint("SHA256:$key", key), checkNotNull(Nick.ofOrNull(Text.of(name), '*')), NickColor.GREEN,
    )

    private fun eventsOf(node: Long, presence: Presence): List<ClubEvent> {
        cluster.club(node).takeEvents().forEach { (to, events) -> seen.getOrPut(to) { mutableListOf() } += events }
        return seen[presence].orEmpty()
    }

    // Alice joins on the leader and says 25 lines, which is more than two snapshots' worth; all nodes but [except] apply them.
    private fun aliceTalks(leader: Long, except: Long? = null) {
        val alice = presence(leader, 1)
        cluster.club(leader).apply(join(alice, "alice"))
        repeat(25) { cluster.club(leader).apply(ClubCommand.Say(alice, "line $it")) }
        cluster.runUntil("every line is said") { eventsOf(leader, alice).count { it == ClubEvent.MessageSaid } == 25 }
        val watcher = presence(leader, 2)
        cluster.club(leader).apply(join(watcher, "watcher"))
        cluster.runUntil("the watcher is in on every node") {
            (1L..3L).filter { it != except }.all { node -> eventsOf(node, alice).any { it is ClubEvent.Joined } }
        }
    }

    // Checks on node [node] that alice is in, and that whoever joins there sees her last lines.
    private fun assertClubAsItWas(node: Long) {
        val copycat = presence(node, 7)
        cluster.club(node).apply(join(copycat, "alice", key = "another key"))
        cluster.runUntil("the nick alice is refused as taken") {
            eventsOf(node, copycat).any { it is ClubEvent.JoinRefused && it.refusal is JoinRefusal.NickTaken }
        }
        val newcomer = presence(node, 8)
        cluster.club(node).apply(join(newcomer, "newcomer"))
        cluster.runUntil("the newcomer is welcomed") { eventsOf(node, newcomer).any { it is ClubEvent.Welcome } }
        val lines = eventsOf(node, newcomer).filterIsInstance<ClubEvent.Said>().map { it.text }
        assertEquals((5..24).map { "line $it" }, lines, "what the newcomer was shown")
    }

    @Test
    fun `a node that starts again after a snapshot has the club as it was`() {
        val leader = startWithLeader()
        val follower = (1L..3L).first { it != leader }
        aliceTalks(leader)
        cluster.stop(follower)
        cluster.start(follower)
        assertClubAsItWas(follower)
    }

    @Test
    fun `a node that was down while the log moved on takes the club from the snapshot of the leader`() {
        val leader = startWithLeader()
        val follower = (1L..3L).first { it != leader }
        cluster.stop(follower)
        aliceTalks(leader, except = follower)
        cluster.start(follower)
        cluster.runUntil("the follower took the snapshot") { cluster.notes[follower].orEmpty().any { "took the snapshot of the leader" in it } }
        assertClubAsItWas(follower)
        assertTrue(cluster.leaderOrNull() == leader, "the leader stayed")
    }
}
