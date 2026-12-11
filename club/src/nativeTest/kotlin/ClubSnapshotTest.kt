package io.github.dandidev.sshc.club

import io.github.dandidev.sshc.node.NodeId
import io.github.dandidev.sshc.text.Text
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val RESERVED = '*'

private fun nick(text: String) = checkNotNull(Nick.ofOrNull(Text.of(text), RESERVED))

private fun presence(node: Long, number: Long) = Presence(NodeId(node), run = 7, number)

private fun join(node: Long, number: Long, name: String, color: NickColor = NickColor.GREEN) =
    ClubCommand.Join(presence(node, number), Fingerprint("SHA256:$name", name), nick(name), color)

/** A club as bytes and back: a club made from a snapshot goes on as the one it was taken from. */
class ClubSnapshotTest {
    // A club with three users, one renamed and one recolored, and messages in the room.
    private fun busyClub(): Club = Club().apply {
        apply(join(1, 1, "alice"))
        apply(join(2, 2, "bob", NickColor.RED))
        apply(join(3, 3, "carol"))
        apply(ClubCommand.Say(presence(1, 1), "hello"))
        apply(ClubCommand.ChangeNick(presence(2, 2), nick("bobby")))
        apply(ClubCommand.ChangeColor(presence(3, 3), NickColor.BLUE))
        repeat(25) { apply(ClubCommand.Say(presence(3, 3), "line $it")) }
        takeEvents()
    }

    private fun restored(club: Club) = assertNotNull(Club.restoredOrNull(club.snapshot(), RESERVED))

    // The same commands, to two clubs, and what each said for whom.
    private val laterCommands = listOf(
        join(1, 4, "dave"),
        join(3, 5, "alice", NickColor.PINK),
        ClubCommand.Say(presence(2, 2), "still here"),
        ClubCommand.ChangeNick(presence(1, 1), nick("bobby")),
        ClubCommand.NodeLost(NodeId(3)),
        ClubCommand.LeaveClub(presence(1, 1)),
    )

    @Test
    fun `a club made from a snapshot says the same as the one it was taken from to what comes after`() {
        val original = busyClub()
        val copy = restored(original)
        for (command in laterCommands) {
            original.apply(command)
            copy.apply(command)
            assertEquals(original.takeEvents(), copy.takeEvents(), "after $command")
        }
    }

    @Test
    fun `a snapshot's bytes are the ones the files on disk hold`() {
        val club = Club().apply {
            apply(join(1, 2, "alice"))
            apply(ClubCommand.Say(presence(1, 2), "hi"))
        }
        assertEquals(
            "0101000000000000000100000000000000070000000000000002000000000000000c0000005348413235363a61" +
                "6c69636505000000616c69636505000000616c69636505000000677265656e010000000000000005000000616c" +
                "69636505000000677265656e020000006869",
            club.snapshot().toHexString(),
        )
    }

    @Test
    fun `a club made from a snapshot has nothing waiting and tells nobody anything`() {
        assertTrue(restored(busyClub()).takeEvents().isEmpty())
    }

    @Test
    fun `the snapshot of a club made from a snapshot is the same bytes`() {
        val original = busyClub()
        assertContentEquals(original.snapshot(), restored(original).snapshot())
    }

    @Test
    fun `a club is written as the version then its users then the last messages`() {
        val club = Club().apply {
            apply(join(1, 2, "al"))
            apply(ClubCommand.Say(presence(1, 2), "hi"))
        }
        val bytes = club.snapshot()
        val long = { value: Long -> ByteArray(8) { (value shr (it * 8)).toByte() } }
        val text = { value: String -> ByteArray(4) { (value.length shr (it * 8)).toByte() } + value.encodeToByteArray() }
        val expected = byteArrayOf(1) + long(1) +
            long(1) + long(7) + long(2) + text("SHA256:al") + text("al") + text("al") + text("green") +
            long(1) + text("al") + text("green") + text("hi")
        assertContentEquals(expected, bytes)
    }

    @Test
    fun `an empty club is restored empty`() {
        val copy = restored(Club())
        copy.apply(join(1, 1, "alice"))
        assertTrue(copy.takeEvents().getValue(presence(1, 1)).first() is ClubEvent.Welcome)
    }

    @Test
    fun `damaged bytes make no club`() {
        val bytes = busyClub().snapshot()
        assertNull(Club.restoredOrNull(ByteArray(0), RESERVED))
        assertNull(Club.restoredOrNull(byteArrayOf(2) + bytes.copyOfRange(1, bytes.size), RESERVED))
        assertNull(Club.restoredOrNull(bytes + 0, RESERVED))
        for (end in bytes.indices) assertNull(Club.restoredOrNull(bytes.copyOf(end), RESERVED), "cut at $end")
    }

    @Test
    fun `a nick that its reader reserves makes no club`() {
        val bytes = busyClub().snapshot()
        assertNull(Club.restoredOrNull(bytes, reservedFirst = 'a'))
    }
}
