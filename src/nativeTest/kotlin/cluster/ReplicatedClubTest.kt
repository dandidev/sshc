package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Fingerprint
import io.github.dandidev.sshc.club.JoinRefusal
import io.github.dandidev.sshc.club.Nick
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.text.Text
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private fun nick(text: String) = checkNotNull(Nick.ofOrNull(Text.of(text), '*'))

/** Three nodes of a cluster, in one process: what a person does on one is in the club of every node, in the same order. */
class ReplicatedClubTest {
    private val cluster = TestCluster()
    private val seen = mutableMapOf<Pair<Long, Long>, MutableList<ClubEvent>>()

    // The presence of the person on node [node], in the run it has now.
    private fun presence(node: Long) = Presence(node, cluster.run(node), 1)

    private fun join(node: Long, name: String, key: String = name) =
        ClubCommand.Join(presence(node), Fingerprint("SHA256:$key", key), nick(name), NickColor.GREEN)

    @AfterTest
    fun close() {
        cluster.close()
    }

    // Takes what node [id]'s club has said for each presence since the last call, and keeps all of it.
    private fun eventsAt(id: Long, of: Long): List<ClubEvent> {
        cluster.club(id).takeEvents().forEach { (presence, events) -> seen.getOrPut(id to presence.node) { mutableListOf() } += events }
        return seen[id to of].orEmpty()
    }

    private fun startWithLeader(): Long {
        cluster.startAll()
        cluster.runUntil("a leader") { cluster.leaderOrNull() != null }
        return assertNotNull(cluster.leaderOrNull())
    }

    @Test
    fun `a join on a follower is answered with a welcome on its own node`() {
        val leader = startWithLeader()
        val follower = (1L..3L).first { it != leader }
        cluster.club(follower).apply(join(follower, "alice"))
        cluster.runUntil("the welcome") { eventsAt(follower, follower).any { it is ClubEvent.Welcome } }
    }

    @Test
    fun `a message of a follower is in the room of every node`() {
        val leader = startWithLeader()
        val others = (1L..3L).filter { it != leader }
        cluster.club(leader).apply(join(leader, "alice"))
        cluster.club(others[0]).apply(join(others[0], "bob"))
        cluster.runUntil("both joined everywhere") { (1L..3L).all { node -> eventsAt(node, leader).any { it is ClubEvent.Joined } } }
        cluster.club(others[0]).apply(ClubCommand.Say(presence(others[0]), "hello"))
        cluster.runUntil("the message reached alice on every node") {
            (1L..3L).all { node -> eventsAt(node, leader).any { it is ClubEvent.Said && it.text == "hello" } }
        }
    }

    @Test
    fun `every node applies the same commands in the same order`() {
        val leader = startWithLeader()
        val bob = (1L..3L).first { it != leader }
        val carol = (1L..3L).first { it != leader && it != bob }
        cluster.club(leader).apply(join(leader, "alice"))
        cluster.club(bob).apply(join(bob, "bob"))
        cluster.club(carol).apply(join(carol, "carol"))
        cluster.runUntil("all three in") { (1L..3L).all { node -> eventsAt(node, leader).count { it is ClubEvent.Joined } == 2 } }
        repeat(5) {
            cluster.club(bob).apply(ClubCommand.Say(presence(bob), "bob $it"))
            cluster.club(carol).apply(ClubCommand.Say(presence(carol), "carol $it"))
            cluster.club(leader).apply(ClubCommand.Say(presence(leader), "alice $it"))
        }
        cluster.runUntil("all messages everywhere") { (1L..3L).all { node -> eventsAt(node, bob).count { it is ClubEvent.Said } == 10 } }
        val said = { node: Long -> eventsAt(node, bob).filterIsInstance<ClubEvent.Said>().map { it.text } }
        assertEquals(said(1), said(2))
        assertEquals(said(1), said(3))
        assertEquals(said(1), said(1).distinct())
    }

    @Test
    fun `a command given before there is a leader waits and is applied once there is one`() {
        cluster.startAll()
        cluster.club(2).apply(join(2, "alice"))
        cluster.runUntil("the welcome") { eventsAt(2, 2).any { it is ClubEvent.Welcome } }
        assertNotNull(cluster.leaderOrNull())
    }

    @Test
    fun `when the leader stops another is elected and the club goes on`() {
        val first = startWithLeader()
        cluster.stop(first)
        cluster.runUntil("another leader") { cluster.leaderOrNull().let { it != null && it != first } }
        val survivor = (1L..3L).first { it != first && it != cluster.leaderOrNull() }
        cluster.club(survivor).apply(join(survivor, "alice"))
        cluster.runUntil("the welcome") { eventsAt(survivor, survivor).any { it is ClubEvent.Welcome } }
    }

    @Test
    fun `a node that starts again from its disk has the club as it was`() {
        val leader = startWithLeader()
        val follower = (1L..3L).first { it != leader }
        cluster.club(leader).apply(join(leader, "alice"))
        cluster.runUntil("alice is in on the follower") { eventsAt(follower, leader).any { it is ClubEvent.Welcome } }
        cluster.stop(follower)
        cluster.start(follower)
        cluster.club(follower).apply(join(follower, "alice", key = "another key"))
        cluster.runUntil("the nick is refused as taken") {
            eventsAt(follower, follower).any { it is ClubEvent.JoinRefused && it.refusal is JoinRefusal.NickTaken }
        }
    }

    @Test
    fun `when a node starts again those who were on its earlier run leave on every node`() {
        val leader = startWithLeader()
        val restarting = (1L..3L).first { it != leader }
        cluster.club(leader).apply(join(leader, "watcher"))
        cluster.club(restarting).apply(join(restarting, "alice"))
        cluster.runUntil("alice is in and seen by the watcher") { eventsAt(leader, leader).any { it is ClubEvent.Joined } }
        cluster.stop(restarting)
        cluster.start(restarting)
        cluster.runUntil("the watcher is told that alice left") { eventsAt(leader, leader).any { it is ClubEvent.Left } }
        cluster.club(restarting).apply(join(restarting, "alice"))
        cluster.runUntil("alice is welcomed again, as her nick and key are free") {
            eventsAt(restarting, restarting).count { it is ClubEvent.Welcome } == 2
        }
    }

    @Test
    fun `those on another node stay when a node starts again`() {
        val leader = startWithLeader()
        val restarting = (1L..3L).first { it != leader }
        val staying = (1L..3L).first { it != leader && it != restarting }
        cluster.club(staying).apply(join(staying, "carol"))
        cluster.runUntil("carol is in") { eventsAt(staying, staying).any { it is ClubEvent.Welcome } }
        cluster.stop(restarting)
        cluster.start(restarting)
        cluster.runUntil("the restart is applied on every node") { cluster.notes.isNotEmpty() || cluster.now > kotlin.time.Duration.parse("5s") }
        cluster.club(leader).apply(join(leader, "dave", key = "carol"))
        cluster.runUntil("dave is refused, as carol's key is still in") {
            eventsAt(leader, leader).any { it is ClubEvent.JoinRefused && it.refusal is JoinRefusal.AlreadyIn }
        }
    }

    @Test
    fun `when the whole cluster starts again no one from before is in the club`() {
        val leader = startWithLeader()
        val other = (1L..3L).first { it != leader }
        cluster.club(leader).apply(join(leader, "alice"))
        cluster.club(other).apply(join(other, "bob"))
        cluster.runUntil("both are in on every node") { (1L..3L).all { node -> eventsAt(node, leader).any { it is ClubEvent.Welcome } && eventsAt(node, other).any { it is ClubEvent.Welcome } } }
        (1L..3L).forEach(cluster::stop)
        seen.clear()
        cluster.startAll()
        cluster.runUntil("a leader again") { cluster.leaderOrNull() != null }
        cluster.club(other).apply(join(other, "alice"))
        cluster.runUntil("alice is welcomed, as no one from before is in") { eventsAt(other, other).any { it is ClubEvent.Welcome } }
    }

    @Test
    fun `a command that can't be read is skipped on every node and the next one is applied`() {
        val leader = startWithLeader()
        cluster.club(leader).propose(byteArrayOf(9, 9, 9))
        cluster.club(leader).apply(join(leader, "alice"))
        cluster.runUntil("the welcome and a skip on every node") {
            eventsAt(leader, leader).any { it is ClubEvent.Welcome } && (1L..3L).all { node -> cluster.notes[node].orEmpty().any { "can't be read" in it } }
        }
    }

    @Test
    fun `a command passed to a node that is not the leader is dropped and told`() {
        val leader = startWithLeader()
        val follower = (1L..3L).first { it != leader }
        cluster.club(follower).receive(
            io.github.dandidev.sshc.link.Received(leader, nodeMessage(NodeMessageKind.COMMAND, io.github.dandidev.sshc.club.encodeCommand(join(leader, "mallory")))),
        )
        assertTrue(cluster.notes[follower].orEmpty().any { "not the leader" in it })
    }

    @Test
    fun `a node that has started is due at the time Raft asked for`() {
        cluster.startAll()
        val due = cluster.club(3).timeUntilDue()
        assertTrue(due > kotlin.time.Duration.ZERO && due < kotlin.time.Duration.INFINITE, "due in $due")
    }

    @Test
    fun `a message of no known kind is dropped and told`() {
        startWithLeader()
        cluster.club(1).receive(io.github.dandidev.sshc.link.Received(2, byteArrayOf(77, 1, 2)))
        cluster.club(1).receive(io.github.dandidev.sshc.link.Received(2, ByteArray(0)))
        assertEquals(2, cluster.notes[1].orEmpty().count { "no known kind" in it })
    }
}

/** What waits for a leader is limited, and the oldest goes first, but the restart of the machine is never dropped. */
class WaitingCommandsTest {
    private val cluster = TestCluster(maxWaitingCommands = 2)

    @AfterTest
    fun close() {
        cluster.close()
    }

    @Test
    fun `commands over the limit drop the oldest and tell`() {
        cluster.startAll()
        val club = cluster.club(2)
        repeat(3) { club.apply(ClubCommand.Say(Presence(2, cluster.run(2), 1), "line $it")) }
        assertEquals(1, cluster.notes[2].orEmpty().count { "waited for a leader too long" in it })
    }

    @Test
    fun `the restart of the machine is not dropped however many commands wait`() {
        cluster.startAll()
        cluster.runUntil("a leader") { cluster.leaderOrNull() != null }
        val leader = checkNotNull(cluster.leaderOrNull())
        val restarting = (1L..3L).first { it != leader }
        val watcher = Presence(leader, cluster.run(leader), 1)
        cluster.club(leader).apply(ClubCommand.Join(watcher, Fingerprint("SHA256:w", "w"), nick("watcher"), NickColor.RED))
        cluster.club(restarting).apply(ClubCommand.Join(Presence(restarting, cluster.run(restarting), 1), Fingerprint("SHA256:a", "a"), nick("alice"), NickColor.RED))
        val heard = mutableListOf<ClubEvent>()
        cluster.runUntil("alice is in") { heard += cluster.club(leader).takeEvents()[watcher].orEmpty(); heard.any { it is ClubEvent.Joined } }
        cluster.stop(restarting)
        cluster.start(restarting)
        repeat(5) { cluster.club(restarting).apply(ClubCommand.Say(Presence(restarting, cluster.run(restarting), 2), "waiting $it")) }
        cluster.runUntil("the watcher is told that alice left") { heard += cluster.club(leader).takeEvents()[watcher].orEmpty(); heard.any { it is ClubEvent.Left } }
    }
}
