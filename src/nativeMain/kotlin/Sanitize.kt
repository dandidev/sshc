package io.github.dandidev.sshc

const val MAX_NICK_LENGTH = 24
const val MAX_LINE_LENGTH = 1024

// The one rule for what may reach another user's terminal or the server log.
// Rejects anything a terminal could act on, or that could fake or reorder a line.
fun isDisplayable(ch: Char): Boolean = when (ch.code) {
    in 0x00..0x1F, in 0x7F..0x9F -> false  // C0, DEL, C1 (U+009B is a one-char CSI)
    0x2028, 0x2029 -> false                // Unicode line / paragraph separators
    in 0x202A..0x202E, in 0x2066..0x2069 -> false  // bidi overrides and isolates
    else -> true
}

// Turns an untrusted name (SSH username or /nick argument) into a safe nick.
fun cleanNick(raw: String, fingerprint: String): String =
    raw.filter(::isDisplayable).trim().truncate(MAX_NICK_LENGTH).trimEnd()
        .ifEmpty { "guest-${shortFingerprint(fingerprint)}" }

fun shortFingerprint(fingerprint: String): String =
    fingerprint.substringAfter("SHA256:").take(8)

// Cuts to at most maxLength chars without leaving half of a surrogate pair behind.
private fun String.truncate(maxLength: Int): String {
    if (length <= maxLength) return this
    val end = if (this[maxLength - 1].isHighSurrogate()) maxLength - 1 else maxLength
    return substring(0, end)
}
