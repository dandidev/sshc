package io.github.dandidev.sshc.club

import io.github.dandidev.sshc.codec.ByteWriter
import io.github.dandidev.sshc.node.NodeId
import io.github.dandidev.sshc.text.Text
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

private const val RESERVED = '*'
private val PRESENCE = Presence(node = NodeId(0x0102030405060708), run = 0x1112131415161718, number = -5)
private val FINGERPRINT = Fingerprint("SHA256:abcdef", "abcdef")

private fun nick(text: String) = checkNotNull(Nick.ofOrNull(Text.of(text), RESERVED))

private fun decode(bytes: ByteArray) = decodeCommandOrNull(bytes, RESERVED)

// A command written by hand, so that a test can put in what [encodeCommand] never would.
private fun written(kind: Int, version: Int = 2, fill: ByteWriter.() -> Unit): ByteArray = ByteWriter().apply {
    byte(version)
    byte(kind)
    long(PRESENCE.node.number)
    long(PRESENCE.run)
    long(PRESENCE.number)
    fill()
}.toByteArray()

private fun ByteWriter.text(value: String) = bytes(value.encodeToByteArray())

private fun join(nickBytes: ByteArray = "alice".encodeToByteArray(), color: String = "red") = written(1) {
    text(FINGERPRINT.text)
    text(FINGERPRINT.short)
    bytes(nickBytes)
    text(color)
}

/** A command as bytes and back: what is written is read, and anything damaged is turned down. */
class CommandCodecTest {
    private val everyKind = listOf(
        ClubCommand.Join(PRESENCE, FINGERPRINT, nick("alice"), NickColor.BLUE),
        ClubCommand.Join(PRESENCE, FINGERPRINT, nick("Ádám 🙂"), NickColor.PINK),
        ClubCommand.Say(PRESENCE, "hello, world"),
        ClubCommand.Say(PRESENCE, ""),
        ClubCommand.Say(PRESENCE, "árvíztűrő 🙂 tükörfúrógép"),
        ClubCommand.ChangeNick(PRESENCE, nick("bob")),
        ClubCommand.LeaveClub(PRESENCE),
        ClubCommand.NodeRestarted(node = NodeId(3), run = -7),
        ClubCommand.NodeLost(node = NodeId(2)),
    ) + NickColor.entries.map { ClubCommand.ChangeColor(PRESENCE, it) }

    @Test
    fun `every kind of command is read back as it was written`() {
        for (command in everyKind) assertEquals(command, decode(encodeCommand(command)), command.toString())
    }

    @Test
    fun `a command's bytes are the ones the logs on disk hold`() {
        val bytes = encodeCommand(ClubCommand.Join(PRESENCE, FINGERPRINT, nick("alice"), NickColor.BLUE))
        assertEquals(
            "020108070605040302011817161514131211fbffffffffffffff0d0000005348413235363a6162636465660600" +
                "000061626364656605000000616c69636504000000626c7565",
            bytes.toHexString(),
        )
    }

    @Test
    fun `the same command is always the same bytes`() {
        for (command in everyKind) assertContentEquals(encodeCommand(command), encodeCommand(command))
    }

    @Test
    fun `a leave is written as the version then the kind then the presence`() {
        assertContentEquals(
            byteArrayOf(2, 5, 8, 7, 6, 5, 4, 3, 2, 1, 0x18, 0x17, 0x16, 0x15, 0x14, 0x13, 0x12, 0x11, -5, -1, -1, -1, -1, -1, -1, -1),
            encodeCommand(ClubCommand.LeaveClub(PRESENCE)),
        )
    }

    @Test
    fun `a restart of a node is written as the version then the kind then the machine and the run`() {
        assertContentEquals(
            byteArrayOf(2, 6, 3, 0, 0, 0, 0, 0, 0, 0, -1, -1, -1, -1, -1, -1, -1, 0x7f),
            encodeCommand(ClubCommand.NodeRestarted(node = NodeId(3), run = Long.MAX_VALUE)),
        )
    }

    @Test
    fun `a lost node is written as the version then the kind then the machine`() {
        assertContentEquals(byteArrayOf(2, 7, 2, 0, 0, 0, 0, 0, 0, 0), encodeCommand(ClubCommand.NodeLost(node = NodeId(2))))
    }

    @Test
    fun `nothing or an unknown version or an unknown kind is turned down`() {
        assertNull(decode(ByteArray(0)))
        assertNull(decode(written(5, version = 3) {}))
        assertNull(decode(written(5, version = 1) {}))
        assertNull(decode(written(5, version = 0) {}))
        assertNull(decode(written(0) {}))
        assertNull(decode(written(8) {}))
    }

    @Test
    fun `bytes that end anywhere too soon are turned down`() {
        for (command in everyKind) {
            val bytes = encodeCommand(command)
            for (length in 0..<bytes.size) assertNull(decode(bytes.copyOf(length)), "$command cut at $length")
        }
    }

    @Test
    fun `a byte too many is turned down`() {
        for (command in everyKind) assertNull(decode(encodeCommand(command) + 0), command.toString())
    }

    @Test
    fun `a nick that breaks the rule is turned down`() {
        assertNotNull(decode(join()))
        assertNull(decode(join("*star".encodeToByteArray())))
        assertNull(decode(join("a".repeat(Nick.MAX_LENGTH + 1).encodeToByteArray())))
        assertNull(decode(join(" alice".encodeToByteArray())))
        assertNull(decode(join("alice ".encodeToByteArray())))
        assertNull(decode(join(ByteArray(0))))
        assertNull(decode(join("ali\u001b[31mce".encodeToByteArray())))
        assertNull(decode(join(byteArrayOf(0x61, 0xff.toByte()))))
    }

    @Test
    fun `the character a nick may not start with is the reader's to name`() {
        val bytes = join("#room".encodeToByteArray())
        assertNotNull(decodeCommandOrNull(bytes, RESERVED))
        assertNull(decodeCommandOrNull(bytes, '#'))
    }

    @Test
    fun `a color that is not written as its label is turned down`() {
        assertNotNull(decode(join(color = "red")))
        assertNull(decode(join(color = "RED")))
        assertNull(decode(join(color = "teal")))
        assertNull(decode(join(color = "")))
        assertNull(decode(written(4) { text("Blue") }))
    }

    @Test
    fun `a message that is not UTF-8 is turned down`() {
        assertNotNull(decode(written(2) { bytes("fine".encodeToByteArray()) }))
        assertNull(decode(written(2) { bytes(byteArrayOf(0x66, 0xc3.toByte())) }))
        assertNull(decode(written(2) { bytes(byteArrayOf(0xff.toByte())) }))
    }

    @Test
    fun `a field longer than the bytes there are or than any the house makes is turned down`() {
        assertNull(decode(written(2) { bytes("hello".encodeToByteArray()) }.let { it.copyOf(it.size - 2) }))
        val oversized = ByteWriter().apply {
            byte(2)
            byte(2)
            long(0)
            long(0)
            long(0)
            bytes(ByteArray(64 * 1024 + 1) { 'a'.code.toByte() })
        }.toByteArray()
        assertNull(decode(oversized))
        val negative = written(2) {}.plus(byteArrayOf(-1, -1, -1, -1))
        assertNull(decode(negative))
    }
}
