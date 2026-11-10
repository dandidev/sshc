package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.terminal.DisplayText.isDisplayable

internal const val MAX_NICK_LENGTH = 24

private const val GUEST_PREFIX = "guest-"
private const val FINGERPRINT_PREFIX = "SHA256:"
private const val SHORT_FINGERPRINT_LENGTH = 8
private const val FIRST_NICK_SUFFIX = 2
private const val NOTICE_MARK = '*'

/**
 * The chat's rules for names.
 *
 * It exists so that what a name may hold, how a nick is tidied and how it's made unique are decided in one
 * place: for the SSH user name a person logs in with, and for every `/nick` after.
 */
public object NickPolicy {
    /**
     * Whether [raw] is a name an honest client could send: OpenSSH itself refuses control characters,
     * so such a name only comes from a client that means harm.
     */
    internal fun isValidName(raw: String): Boolean = raw.all(::isDisplayable)

    /** Turns an untrusted name (SSH username or /nick argument) into a safe nick. */
    public fun cleanNick(raw: String, fingerprint: String): String =
        raw.filter(::isDisplayable).trim().trimStart(NOTICE_MARK, ' ') // it would pass for a server notice
            .truncate(MAX_NICK_LENGTH).trimEnd()
            .ifEmpty { "$GUEST_PREFIX${shortFingerprint(fingerprint)}" }

    /** Returns wanted if it's free, otherwise wanted with the first free numeric suffix ("alice-2"). */
    internal fun uniqueNick(wanted: String, isTaken: (String) -> Boolean): String {
        if (!isTaken(wanted)) return wanted
        var n = FIRST_NICK_SUFFIX
        while (true) {
            val suffix = "-$n"
            val candidate = wanted.truncate(MAX_NICK_LENGTH - suffix.length) + suffix
            if (!isTaken(candidate)) return candidate
            n++
        }
    }

    /** The part of [fingerprint] that's short enough to show next to a name. */
    public fun shortFingerprint(fingerprint: String): String =
        fingerprint.substringAfter(FINGERPRINT_PREFIX).take(SHORT_FINGERPRINT_LENGTH)
}

// Cuts to at most maxLength chars without leaving half of a surrogate pair behind.
private fun String.truncate(maxLength: Int): String {
    if (length <= maxLength) return this
    val end = if (this[maxLength - 1].isHighSurrogate()) maxLength - 1 else maxLength
    return substring(0, end)
}
