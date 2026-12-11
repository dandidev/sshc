package io.github.dandidev.sshc.club.internal

import io.github.dandidev.sshc.club.Fingerprint
import io.github.dandidev.sshc.club.Nick
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.club.Profile
import io.github.dandidev.sshc.codec.ByteReader
import io.github.dandidev.sshc.codec.ByteWriter
import io.github.dandidev.sshc.codec.DamagedBytes
import io.github.dandidev.sshc.node.NodeId
import io.github.dandidev.sshc.text.Text

// The club's values as bytes, the same in a command and in a snapshot of the club: a presence as its three numbers, a
// text as its length and UTF-8 bytes, a color by its label.

// No field the house makes is longer than this; a longer one is damage.
private const val MAX_FIELD_BYTES = 64 * 1024

/** Writes [presence]. */
internal fun ByteWriter.presence(presence: Presence) {
    long(presence.node.number)
    long(presence.run)
    long(presence.number)
}

/** Writes [value] as UTF-8. */
internal fun ByteWriter.text(value: String) = bytes(value.encodeToByteArray())

/** Writes [fingerprint], its text then its short part. */
internal fun ByteWriter.fingerprint(fingerprint: Fingerprint) {
    text(fingerprint.text)
    text(fingerprint.short)
}

/** Writes [profile], its nick then its color. */
internal fun ByteWriter.profile(profile: Profile) {
    text(profile.nick.toString())
    text(profile.color.label)
}

/** Reads a presence. */
internal fun ByteReader.presence(): Presence = Presence(NodeId(long()), long(), long())

/** Reads a text, strictly, so that bytes that aren't UTF-8 are damage and not a different text. */
internal fun ByteReader.string(): String =
    try {
        bytes(MAX_FIELD_BYTES).decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        throw DamagedBytes()
    }

/** Reads a fingerprint. */
internal fun ByteReader.fingerprint(): Fingerprint = Fingerprint(string(), string())

/** Reads a nick, or null if it breaks the rule of [Nick], whose reserved first character is [reservedFirst]. */
internal fun ByteReader.nick(reservedFirst: Char): Nick? = Nick.ofOrNull(Text.ofBytes(bytes(MAX_FIELD_BYTES)), reservedFirst)

/**
 * Reads a color, or null if it isn't one: a color is written by its label, in the one form that was written, so two
 * byte strings are never one value.
 */
internal fun ByteReader.color(): NickColor? = string().let { label -> NickColor.namedOrNull(label)?.takeIf { it.label == label } }

/** Reads a profile, or null if its nick or its color isn't one; no nick starts with [reservedFirst]. */
internal fun ByteReader.profile(reservedFirst: Char): Profile? {
    val nick = nick(reservedFirst)
    val color = color()
    return if (nick == null || color == null) null else Profile(nick, color)
}
