package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.terminal.DisplayText.isDisplayable

internal const val MAX_NICK_LENGTH = 24

private const val GUEST_PREFIX = "guest-"
private const val FINGERPRINT_PREFIX = "SHA256:"
private const val SHORT_FINGERPRINT_LENGTH = 8
private const val FIRST_NICK_SUFFIX = 2
private const val NOTICE_MARK = '*'

/**
 * The chat's rules for names: what a name may hold and how a nick is tidied and made unique, at login and at
 * each `/nick`.
 */
public object NickPolicy {
    /** Whether [raw] holds no control characters, which OpenSSH refuses itself, so only a hostile client sends them. */
    public fun isValidName(raw: String): Boolean = raw.all(::isDisplayable)

    /**
     * Turns an untrusted name, an SSH username or a `/nick` argument, into a safe nick: without control characters
     * and without invisible ones, which would make two nicks look the same.
     */
    public fun cleanNick(raw: String, fingerprint: String): String =
        raw.filter { isDisplayable(it) && !isInvisible(it) }.trim()
            .trimStart(NOTICE_MARK, ' ') // it would pass for a server notice, and an invisible character would hide it
            .truncate(MAX_NICK_LENGTH).trimEnd()
            .ifEmpty { "$GUEST_PREFIX${shortFingerprint(fingerprint)}" }

    /** Returns [wanted] if it's free, otherwise [wanted] with the first free numeric suffix ("alice-2"). */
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

    /** Returns the part of [fingerprint] that's short enough to show next to a name. */
    public fun shortFingerprint(fingerprint: String): String =
        fingerprint.substringAfter(FINGERPRINT_PREFIX).take(SHORT_FINGERPRINT_LENGTH)
}

// Zero-width characters, the soft hyphen, direction marks and the like: they show as nothing. Kept in messages, where a
// zero-width joiner holds an emoji together, but not in a nick, which is how a person is told from another.
private fun isInvisible(ch: Char): Boolean = ch.category == CharCategory.FORMAT

// Cuts to at most maxLength chars without leaving half of a surrogate pair behind.
private fun String.truncate(maxLength: Int): String {
    if (length <= maxLength) return this
    val end = if (this[maxLength - 1].isHighSurrogate()) maxLength - 1 else maxLength
    return substring(0, end)
}
