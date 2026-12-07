package io.github.dandidev.sshc.club.internal

import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Fingerprint
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.club.Profile

/** The version of the bytes a snapshot is written as, its first byte; a change of the format is a new one. */
internal const val SNAPSHOT_FORMAT_VERSION = 1

/** One user as a snapshot holds them. */
internal class SnapshotUser(val presence: Presence, val fingerprint: Fingerprint, val profile: Profile)

/** What a club is, without what waits to be taken: its users in the order they came, and the room's last messages. */
internal class ClubState(val users: List<SnapshotUser>, val lastMessages: List<ClubEvent.Said>)

/**
 * A [ClubState] as bytes and back: the version, the users, each with their presence, fingerprint, nick and color, then
 * the room's last messages, each with the nick and color it was said with and its text. What is read is checked as a
 * command is, and must use all the bytes.
 */
internal object ClubSnapshotCodec {
    fun encode(state: ClubState): ByteArray {
        val out = ByteWriter()
        out.byte(SNAPSHOT_FORMAT_VERSION)
        out.long(state.users.size.toLong())
        for (user in state.users) {
            out.presence(user.presence)
            out.fingerprint(user.fingerprint)
            out.profile(user.profile)
        }
        out.long(state.lastMessages.size.toLong())
        for (said in state.lastMessages) {
            out.profile(said.profile)
            out.text(said.text)
        }
        return out.toByteArray()
    }

    fun decodeOrNull(bytes: ByteArray, reservedFirst: Char): ClubState? = try {
        val reader = ByteReader(bytes)
        if (reader.byte() != SNAPSHOT_FORMAT_VERSION) null else read(reader, reservedFirst)?.takeIf { reader.left == 0 }
    } catch (_: DamagedBytes) {
        null
    }

    private fun read(reader: ByteReader, reservedFirst: Char): ClubState? {
        val users = List(reader.count()) {
            val presence = reader.presence()
            val fingerprint = reader.fingerprint()
            SnapshotUser(presence, fingerprint, reader.profile(reservedFirst) ?: return null)
        }
        val lastMessages = List(reader.count()) {
            val profile = reader.profile(reservedFirst) ?: return null
            ClubEvent.Said(profile, reader.string())
        }
        return ClubState(users, lastMessages)
    }

    private fun ByteWriter.profile(profile: Profile) {
        text(profile.nick.toString())
        text(profile.color.label)
    }

    private fun ByteReader.profile(reservedFirst: Char): Profile? {
        val nick = nick(reservedFirst)
        val color = color()
        return if (nick == null || color == null) null else Profile(nick, color)
    }

    // A count is never more than the bytes left, as each item takes at least one.
    private fun ByteReader.count(): Int {
        val count = long()
        if (count < 0 || count > left) throw DamagedBytes()
        return count.toInt()
    }
}
