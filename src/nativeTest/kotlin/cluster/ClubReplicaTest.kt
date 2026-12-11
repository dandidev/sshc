package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Fingerprint
import io.github.dandidev.sshc.club.Nick
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.club.encodeCommand
import io.github.dandidev.sshc.node.NodeId
import io.github.dandidev.sshc.text.Text
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The replica of a node: changed by the bytes of commands, and replaced whole by a snapshot. */
class ClubReplicaTest {
    private val notes = mutableListOf<String>()
    private val presence = Presence(NodeId(1), run = 1, number = 1)

    private fun replica() = ClubReplica(reservedFirst = '*', note = { notes += it })

    private fun join() = encodeCommand(
        ClubCommand.Join(presence, Fingerprint("SHA256:a", "a"), checkNotNull(Nick.ofOrNull(Text.of("alice"), '*')), NickColor.RED),
    )

    @Test
    fun `a command given as bytes is applied to the club`() {
        val replica = replica()
        replica.apply(join())
        assertIs<ClubEvent.Welcome>(replica.takeEvents().getValue(presence).first())
        assertTrue(notes.isEmpty())
    }

    @Test
    fun `bytes that are no command are skipped and told`() {
        val replica = replica()
        replica.apply(byteArrayOf(9, 9, 9))
        assertTrue(replica.takeEvents().isEmpty())
        assertEquals(listOf("skipped a command of the log that can't be read"), notes)
    }

    @Test
    fun `a snapshot takes the place of what the replica held`() {
        val full = replica().apply { apply(join()) }
        val other = replica()
        other.restore(full.snapshot())
        assertContentEquals(full.snapshot(), other.snapshot())
    }
}
