package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.terminal.DisplayText.isVisible

private const val FINGERPRINT_PREFIX = "SHA256:"
private const val SHORT_FINGERPRINT_LENGTH = 8
private const val NOTICE_MARK = '*'
private const val REPLACEMENT_CHARACTER = '�' // what a byte that isn't UTF-8 became

/**
 * The chat's one rule for names, at login and at each `/nick` alike: a name is a nick as it is, or it is refused;
 * nothing is tidied.
 */
public object NickPolicy {
    /** The most characters a nick may have, each code point counted once, so that an emoji is one. */
    public const val MAX_NICK_LENGTH: Int = 24

    /**
     * Whether [nick] may be a nick as it is: it shows whole, by the rule of `DisplayText`, so that two nicks can't
     * look the same and none can act on a terminal; it holds no byte that wasn't UTF-8; it has 1 to [MAX_NICK_LENGTH]
     * characters; it neither starts nor ends with a space; and it doesn't start with `*`, which would pass for a
     * server notice.
     */
    public fun isAllowed(nick: String): Boolean =
        nick.isNotEmpty() && isVisible(nick) && REPLACEMENT_CHARACTER !in nick &&
            codePointCount(nick) <= MAX_NICK_LENGTH &&
            !nick.first().isWhitespace() && !nick.last().isWhitespace() && nick.first() != NOTICE_MARK

    /** Returns the part of [fingerprint] that's short enough to show next to a name. */
    public fun shortFingerprint(fingerprint: String): String =
        fingerprint.substringAfter(FINGERPRINT_PREFIX).take(SHORT_FINGERPRINT_LENGTH)
}

// A visible text has whole surrogate pairs only, so each low surrogate ends one character above U+FFFF.
private fun codePointCount(text: String): Int = text.length - text.count { it.isLowSurrogate() }
