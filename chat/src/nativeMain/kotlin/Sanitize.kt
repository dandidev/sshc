package io.github.dandidev.sshc.chat

internal const val MAX_NICK_LENGTH = 24

private const val GUEST_PREFIX = "guest-"
private const val FINGERPRINT_PREFIX = "SHA256:"
private const val SHORT_FINGERPRINT_LENGTH = 8
private const val FIRST_NICK_SUFFIX = 2
private const val LOG_FIELD_SEPARATOR = ';'
private const val LOG_SEPARATOR_REPLACEMENT = '_'
private const val NOTICE_MARK = '*'

private val C0_CONTROLS = 0x00..0x1F
private val DEL_AND_C1_CONTROLS = 0x7F..0x9F // U+009B alone is a CSI
private val LINE_SEPARATORS = 0x2028..0x2029
private val BIDI_OVERRIDES = 0x202A..0x202E
private val BIDI_ISOLATES = 0x2066..0x2069

/**
 * The one rule for what may reach another user's terminal or the server log.
 * Rejects anything a terminal could act on, or that could fake or reorder a line.
 */
internal fun isDisplayable(ch: Char): Boolean = when (ch.code) {
    in C0_CONTROLS, in DEL_AND_C1_CONTROLS, in LINE_SEPARATORS, in BIDI_OVERRIDES, in BIDI_ISOLATES -> false
    else -> true
}

/**
 * Whether [raw] is a name an honest client could send: OpenSSH itself refuses control characters,
 * so such a name only comes from a client that means harm.
 */
internal fun isValidName(raw: String): Boolean = raw.all(::isDisplayable)

/** Turns an untrusted name (SSH username or /nick argument) into a safe nick. */
internal fun cleanNick(raw: String, fingerprint: String): String =
    raw.filter(::isDisplayable).trim().trimStart(NOTICE_MARK, ' ') // it would pass for a server notice
        .truncate(MAX_NICK_LENGTH).trimEnd()
        .ifEmpty { "$GUEST_PREFIX${shortFingerprint(fingerprint)}" }

/** Returns wanted if it's free, otherwise wanted with the first free numeric suffix ("alice-2"). */
internal fun findUniqueNick(wanted: String, isTaken: (String) -> Boolean): String {
    if (!isTaken(wanted)) return wanted
    var n = FIRST_NICK_SUFFIX
    while (true) {
        val suffix = "-$n"
        val candidate = wanted.truncate(MAX_NICK_LENGTH - suffix.length) + suffix
        if (!isTaken(candidate)) return candidate
        n++
    }
}

/** Log lines are ";"-separated, and a nick may contain that character. */
internal fun toLogField(value: String): String = value.replace(LOG_FIELD_SEPARATOR, LOG_SEPARATOR_REPLACEMENT)

/** The part of [fingerprint] that's short enough to show next to a name. */
internal fun shortFingerprint(fingerprint: String): String =
    fingerprint.substringAfter(FINGERPRINT_PREFIX).take(SHORT_FINGERPRINT_LENGTH)

// Cuts to at most maxLength chars without leaving half of a surrogate pair behind.
private fun String.truncate(maxLength: Int): String {
    if (length <= maxLength) return this
    val end = if (this[maxLength - 1].isHighSurrogate()) maxLength - 1 else maxLength
    return substring(0, end)
}
