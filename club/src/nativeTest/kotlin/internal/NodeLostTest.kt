package io.github.dandidev.sshc.club.internal

import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.node.NodeId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A machine the cluster takes for gone: everyone on it leaves, whatever their run, and each is told they are out. */
class NodeLostTest : ClubTestBase() {
    private fun on(node: Long, run: Long, name: String) = Presence(NodeId(node), run, name.hashCode().toLong())

    private fun lost(node: Long) = club.apply(ClubCommand.NodeLost(NodeId(node)))

    @Test
    fun `everyone on the machine leaves whatever their run and the others are told`() {
        val earlier = join("earlier", on(1, 1, "earlier")).also { it.takeEvents() }
        val later = join("later", on(1, 2, "later")).also { it.takeEvents() }
        val watcher = join("watcher", on(2, 7, "watcher")).also { it.takeEvents() }
        lost(node = 1)
        assertEquals(
            listOf(ClubEvent.Left(earlier.profile, earlier.fingerprint), ClubEvent.Left(later.profile, later.fingerprint)),
            watcher.takeEvents().filterIsInstance<ClubEvent.Left>(),
        )
    }

    @Test
    fun `each one removed is told so and nothing else`() {
        val gone = join("gone", on(1, 1, "gone")).also { it.takeEvents() }
        join("other", on(1, 1, "other"))
        lost(node = 1)
        assertEquals(listOf(ClubEvent.Removed), gone.takeEvents())
    }

    @Test
    fun `those of another machine stay and are not told they are removed`() {
        val other = join("other", on(2, 1, "other")).also { it.takeEvents() }
        val watcher = join("watcher", on(3, 1, "watcher")).also { it.takeEvents() }
        other.takeEvents()
        lost(node = 1)
        assertTrue(other.takeEvents().isEmpty())
        say(other, "still here")
        assertTrue(watcher.takeEvents().any { it is ClubEvent.Said })
    }

    @Test
    fun `the nick and the key of someone removed are free again`() {
        join("alice", on(1, 1, "alice"))
        lost(node = 1)
        val again = join("alice", on(2, 1, "alice"))
        assertIs<ClubEvent.Welcome>(again.takeEvents().first())
    }

    @Test
    fun `the same machine lost twice changes nothing more`() {
        val watcher = join("watcher", on(2, 7, "watcher")).also { it.takeEvents() }
        join("gone", on(1, 1, "gone"))
        lost(node = 1)
        watcher.takeEvents()
        lost(node = 1)
        assertTrue(watcher.takeEvents().isEmpty())
    }

    @Test
    fun `whoever joins on the machine after it was lost is in`() {
        lost(node = 1)
        val back = join("back", on(1, 3, "back"))
        assertIs<ClubEvent.Welcome>(back.takeEvents().first())
    }
}
