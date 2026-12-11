package io.github.dandidev.sshc.club.internal

import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.Nick
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Profile
import io.github.dandidev.sshc.codec.ByteReader
import io.github.dandidev.sshc.codec.ByteWriter
import io.github.dandidev.sshc.codec.DamagedBytes
import io.github.dandidev.sshc.node.NodeId

/** The version of the bytes a command is written as, the first byte of each; a change of the format is a new one. */
internal const val COMMAND_FORMAT_VERSION = 2

private const val JOIN = 1
private const val SAY = 2
private const val CHANGE_NICK = 3
private const val CHANGE_COLOR = 4
private const val LEAVE_CLUB = 5
private const val NODE_RESTARTED = 6
private const val NODE_LOST = 7

/**
 * A [ClubCommand] as bytes and back: the version, the kind, the presence, then the fields of the kind, each text as its
 * length and UTF-8 bytes and a color by its label. What is read is checked by the rules of the types that are built
 * (a [Nick], a [NickColor]) and must use all the bytes, so what is turned down is damage, not a command that is wrong:
 * whether a command is right is the club's to decide, in the order of the log.
 */
internal object CommandCodec {
    fun encode(command: ClubCommand): ByteArray {
        val out = ByteWriter()
        out.byte(COMMAND_FORMAT_VERSION)
        when (command) {
            is ClubCommand.Join -> {
                out.byte(JOIN)
                out.presence(command.presence)
                out.fingerprint(command.fingerprint)
                out.profile(Profile(command.wantedNick, command.color))
            }
            is ClubCommand.Say -> {
                out.byte(SAY)
                out.presence(command.presence)
                out.text(command.text)
            }
            is ClubCommand.ChangeNick -> {
                out.byte(CHANGE_NICK)
                out.presence(command.presence)
                out.text(command.wantedNick.toString())
            }
            is ClubCommand.ChangeColor -> {
                out.byte(CHANGE_COLOR)
                out.presence(command.presence)
                out.text(command.color.label)
            }
            is ClubCommand.LeaveClub -> {
                out.byte(LEAVE_CLUB)
                out.presence(command.presence)
            }
            is ClubCommand.NodeRestarted -> {
                out.byte(NODE_RESTARTED)
                out.long(command.node.number)
                out.long(command.run)
            }
            is ClubCommand.NodeLost -> {
                out.byte(NODE_LOST)
                out.long(command.node.number)
            }
        }
        return out.toByteArray()
    }

    fun decodeOrNull(bytes: ByteArray, reservedFirst: Char): ClubCommand? = try {
        val reader = ByteReader(bytes)
        val command = if (reader.byte() != COMMAND_FORMAT_VERSION) null else read(reader, reservedFirst)
        command.takeIf { reader.left == 0 }
    } catch (_: DamagedBytes) {
        null
    }

    private fun read(reader: ByteReader, reservedFirst: Char): ClubCommand? {
        val kind = reader.byte()
        if (kind == NODE_RESTARTED) return ClubCommand.NodeRestarted(NodeId(reader.long()), reader.long())
        if (kind == NODE_LOST) return ClubCommand.NodeLost(NodeId(reader.long()))
        val presence = reader.presence()
        return when (kind) {
            JOIN -> {
                val fingerprint = reader.fingerprint()
                reader.profile(reservedFirst)?.let { ClubCommand.Join(presence, fingerprint, it.nick, it.color) }
            }
            SAY -> ClubCommand.Say(presence, reader.string())
            CHANGE_NICK -> reader.nick(reservedFirst)?.let { ClubCommand.ChangeNick(presence, it) }
            CHANGE_COLOR -> reader.color()?.let { ClubCommand.ChangeColor(presence, it) }
            LEAVE_CLUB -> ClubCommand.LeaveClub(presence)
            else -> null
        }
    }
}
