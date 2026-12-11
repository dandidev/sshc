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
import kotlin.time.Duration.Companion.seconds

private fun nick(text: String) = checkNotNull(Nick.ofOrNull(Text.of(text), '*'))

/** Three nodes of a cluster, in one process: what a person does on one is in the club of every node, in the same order. */
class ReplicatedClubTest {
    private val cluster = TestCluster()
    private val seen = mutableMapOf<Pair<Long, Long>, MutableList<ClubEvent>>()

    // The presence of the person on node [node], in the run it has now.
    private fun presence(node: Long) = Presence(NodeId(node), cluster.run(node), 1)

    private fun join(node: Long, name: String, key: String = name) =
        ClubCommand.Join(presence(node), Fingerprint("SHA256:$key", key), nick(name), NickColor.GREEN)

    @AfterTest
    fun close() {
        cluster.close()
    }

    // Takes what node [id]'s club has said for each presence since the last call, and keeps all of it.
    private fun eventsAt(id: Long, of: Long): List<ClubEvent> {
        cluster.club(id).takeEvents().forEach { (presence, events) -> seen.getOrPut(id to presence.node.number) { mutableListOf() } += events }
        return seen[id to of].orEmpty()
    }

    private fun startWithLeader(): Long {
        cluster.startAll()
        cluster.runUntil("a leader") { cluster.leaderOrNull() != null }
        return assertNotNull(cluster.leaderOrNull())
    }

    @Test
    fun `every node tells the leader it knows and tells it again when another is elected`() {
        val first = startWithLeader()
        cluster.runUntil("every node tells the leader") { (1L..3L).all { leaderNoteOf(NodeId(first)) in cluster.notes[it].orEmpty() } }
        cluster.stop(first)
        cluster.runUntil("a new leader") { cluster.leaderOrNull().let { it != null && it != first } }
        val second = assertNotNull(cluster.leaderOrNull())
        val others = (1L..3L).filter { it != first }
        cluster.runUntil("the others tell the new leader") { others.all { leaderNoteOf(NodeId(second)) in cluster.notes[it].orEmpty() } }
        assertEquals(1, cluster.notes.getValue(second).count { it == leaderNoteOf(NodeId(first)) }, "a leader is told once, not every round")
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

    // Alice in on a follower, which is returned, and the watcher on the leader has seen her come.
    private fun aliceOnAFollower(leader: Long): Long {
        val follower = (1L..3L).first { it != leader }
        cluster.club(leader).apply(join(leader, "watcher"))
        cluster.club(follower).apply(join(follower, "alice"))
        cluster.runUntil("alice is in and seen by the watcher") { eventsAt(leader, leader).any { it is ClubEvent.Joined } }
        return follower
    }

    @Test
    fun `the people of a node silent for 10 s leave on every node and not before`() {
        val leader = startWithLeader()
        val silent = aliceOnAFollower(leader)
        val other = (1L..3L).first { it != leader && it != silent }
        cluster.stop(silent)
        val stoppedAt = cluster.now
        cluster.runUntil("the watcher is told that alice left") { eventsAt(leader, leader).any { it is ClubEvent.Left } }
        val after = cluster.now - stoppedAt
        assertTrue(after >= 10.seconds && after < 11.seconds, "alice left $after after her node stopped")
        cluster.club(other).apply(join(other, "alice"))
        cluster.runUntil("alice is welcomed on another node, as her nick and key are free") {
            eventsAt(other, other).any { it is ClubEvent.Welcome }
        }
    }

    @Test
    fun `a shorter silence takes a stopped node for gone sooner`() {
        val quick = TestCluster(silence = 3.seconds)
        try {
            quick.startAll()
            quick.runUntil("a leader") { quick.leaderOrNull() != null }
            val leader = assertNotNull(quick.leaderOrNull())
            val stopped = (1L..3L).first { it != leader }
            quick.stop(stopped)
            val stoppedAt = quick.now
            quick.runUntil("the leader gives node $stopped up") { quick.notes.getValue(leader).any { "node $stopped has been silent" in it } }
            val after = quick.now - stoppedAt
            assertTrue(after >= 3.seconds && after < 4.seconds, "given up $after after it stopped")
        } finally {
            quick.close()
        }
    }

    @Test
    fun `a node that was cut off and comes back lets its people go`() {
        val leader = startWithLeader()
        val cutOff = aliceOnAFollower(leader)
        cluster.pause(cutOff)
        cluster.runUntil("the watcher is told that alice left") { eventsAt(leader, leader).any { it is ClubEvent.Left } }
        cluster.resume(cutOff)
        cluster.runUntil("alice's node is told she was removed") { ClubEvent.Removed in eventsAt(cutOff, cutOff) }
    }

    @Test
    fun `no node is taken for gone while all of them run`() {
        val leader = startWithLeader()
        aliceOnAFollower(leader)
        val end = cluster.now + 15.seconds
        cluster.runUntil("15 s of the cluster running") { cluster.now >= end }
        assertTrue(eventsAt(leader, leader).none { it is ClubEvent.Left }, "${eventsAt(leader, leader)}")
        assertTrue((1L..3L).none { cluster.club(it).isCutOff })
    }

    @Test
    fun `a leader left without a majority is cut off 10 s after it last was the leader`() {
        val leader = startWithLeader()
        (1L..3L).filter { it != leader }.forEach(cluster::stop)
        cluster.runUntil("the leader steps down") { !cluster.club(leader).isLeader }
        val steppedDownAt = cluster.now
        cluster.runUntil("the node takes itself for cut off") { cluster.club(leader).isCutOff }
        assertTrue(cluster.now - steppedDownAt <= 10.seconds, "cut off ${cluster.now - steppedDownAt} after it stepped down")
    }

    @Test
    fun `a follower left alone is cut off 10 s after it last knew a leader and not before`() {
        val leader = startWithLeader()
        val alone = (1L..3L).first { it != leader }
        (1L..3L).filter { it != alone }.forEach(cluster::stop)
        val stoppedAt = cluster.now
        cluster.runUntil("the node takes itself for cut off") { cluster.club(alone).isCutOff }
        assertTrue(cluster.now - stoppedAt >= 10.seconds, "cut off ${cluster.now - stoppedAt} after the others stopped")
    }

    @Test
    fun `a new leader takes a silent node for gone counting from its election`() {
        val first = startWithLeader()
        cluster.club(first).apply(join(first, "alice"))
        val watching = (1L..3L).first { it != first }
        cluster.club(watching).apply(join(watching, "watcher"))
        cluster.runUntil("the watcher sees alice") { eventsAt(watching, watching).any { it is ClubEvent.Welcome } && eventsAt(watching, first).any { it is ClubEvent.Welcome } }
        cluster.stop(first)
        cluster.runUntil("another leader") { cluster.leaderOrNull().let { it != null && it != first } }
        val electedAt = cluster.now
        cluster.runUntil("the watcher is told that alice left") { eventsAt(watching, watching).any { it is ClubEvent.Left } }
        assertTrue(cluster.now - electedAt >= 10.seconds, "alice left ${cluster.now - electedAt} after the election")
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
            io.github.dandidev.sshc.link.Received(NodeId(leader), nodeMessage(NodeMessageKind.COMMAND, io.github.dandidev.sshc.club.encodeCommand(join(leader, "mallory")))),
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
        cluster.club(1).receive(io.github.dandidev.sshc.link.Received(NodeId(2), byteArrayOf(77, 1, 2)))
        cluster.club(1).receive(io.github.dandidev.sshc.link.Received(NodeId(2), ByteArray(0)))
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
        repeat(3) { club.apply(ClubCommand.Say(Presence(NodeId(2), cluster.run(2), 1), "line $it")) }
        assertEquals(1, cluster.notes[2].orEmpty().count { "waited for a leader too long" in it })
    }

    @Test
    fun `the restart of the machine is not dropped however many commands wait`() {
        cluster.startAll()
        cluster.runUntil("a leader") { cluster.leaderOrNull() != null }
        val leader = checkNotNull(cluster.leaderOrNull())
        val restarting = (1L..3L).first { it != leader }
        val watcher = Presence(NodeId(leader), cluster.run(leader), 1)
        cluster.club(leader).apply(ClubCommand.Join(watcher, Fingerprint("SHA256:w", "w"), nick("watcher"), NickColor.RED))
        cluster.club(restarting).apply(ClubCommand.Join(Presence(NodeId(restarting), cluster.run(restarting), 1), Fingerprint("SHA256:a", "a"), nick("alice"), NickColor.RED))
        val heard = mutableListOf<ClubEvent>()
        cluster.runUntil("alice is in") { heard += cluster.club(leader).takeEvents()[watcher].orEmpty(); heard.any { it is ClubEvent.Joined } }
        cluster.stop(restarting)
        cluster.start(restarting)
        repeat(5) { cluster.club(restarting).apply(ClubCommand.Say(Presence(NodeId(restarting), cluster.run(restarting), 2), "waiting $it")) }
        cluster.runUntil("the watcher is told that alice left") { heard += cluster.club(leader).takeEvents()[watcher].orEmpty(); heard.any { it is ClubEvent.Left } }
    }
}
