package io.github.dandidev.sshc.club.internal

import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.JoinRefusal
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.node.NodeId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A machine that begins a new run: those who came in on its earlier runs have lost their connections, and leave. */
class NodeRestartedTest : ClubTestBase() {
    private fun on(node: Long, run: Long, name: String) = Presence(NodeId(node), run, name.hashCode().toLong())

    private fun restarted(node: Long, run: Long) = club.apply(ClubCommand.NodeRestarted(NodeId(node), run))

    @Test
    fun `those of an earlier run of the machine leave and the others are told`() {
        val ghost = join("ghost", on(1, 1, "ghost")).also { it.takeEvents() }
        val watcher = join("watcher", on(2, 7, "watcher")).also { it.takeEvents() }
        restarted(node = 1, run = 2)
        assertEquals(listOf(ClubEvent.Left(ghost.profile, ghost.fingerprint)), watcher.takeEvents().filterIsInstance<ClubEvent.Left>())
    }

    @Test
    fun `those of the new run of the machine stay`() {
        val staying = join("staying", on(1, 2, "staying")).also { it.takeEvents() }
        val watcher = join("watcher", on(2, 7, "watcher")).also { it.takeEvents() }
        restarted(node = 1, run = 2)
        assertTrue(watcher.takeEvents().none { it is ClubEvent.Left })
        say(staying, "still here")
        assertTrue(watcher.takeEvents().any { it is ClubEvent.Said })
    }

    @Test
    fun `those of another machine stay whatever their run`() {
        val other = join("other", on(2, 1, "other")).also { it.takeEvents() }
        val watcher = join("watcher", on(3, 1, "watcher")).also { it.takeEvents() }
        restarted(node = 1, run = 9)
        assertTrue(watcher.takeEvents().none { it is ClubEvent.Left })
        say(other, "still here")
        assertTrue(watcher.takeEvents().any { it is ClubEvent.Said })
    }

    @Test
    fun `the nick and the key of someone who left are free again`() {
        join("alice", on(1, 1, "alice"))
        restarted(node = 1, run = 2)
        val again = join("alice", on(1, 2, "alice"))
        assertIs<ClubEvent.Welcome>(again.takeEvents().first())
    }

    @Test
    fun `before the restart the nick is taken`() {
        join("alice", on(1, 1, "alice"))
        val another = join("alice", on(2, 1, "alice"), fingerprint = fingerprint("other key"))
        assertEquals(JoinRefusal.NickTaken(nick("alice")), (another.takeEvents().single() as ClubEvent.JoinRefused).refusal)
    }

    @Test
    fun `the same restart said twice changes nothing more`() {
        val watcher = join("watcher", on(2, 7, "watcher")).also { it.takeEvents() }
        join("ghost", on(1, 1, "ghost"))
        restarted(node = 1, run = 2)
        watcher.takeEvents()
        restarted(node = 1, run = 2)
        assertTrue(watcher.takeEvents().isEmpty())
    }

    @Test
    fun `a machine with no one in the club changes nothing`() {
        val watcher = join("watcher", on(2, 7, "watcher")).also { it.takeEvents() }
        restarted(node = 5, run = 1)
        assertTrue(watcher.takeEvents().isEmpty())
    }

    @Test
    fun `those who left are shown nothing more`() {
        val ghost = join("ghost", on(1, 1, "ghost"))
        ghost.takeEvents()
        restarted(node = 1, run = 2)
        assertTrue(ghost.takeEvents().isEmpty())
    }
}
