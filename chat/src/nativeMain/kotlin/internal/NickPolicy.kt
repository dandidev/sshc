package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.NickRules
import io.github.dandidev.sshc.text.Characters
import io.github.dandidev.sshc.text.DisplayText.isVisible
import io.github.dandidev.sshc.text.Utf8

// Counted in characters, so that an emoji is one.
internal const val MAX_NICK_LENGTH = 24

/**
 * The chat's one rule for names, at login and at each `/nick` alike: a name is a nick as it is, or it is refused;
 * nothing is tidied. No nick starts with [reservedFirst].
 */
internal class NickPolicy(private val reservedFirst: Char) {
    /** What a refused person is to be told of the rule. */
    val rules = NickRules(MAX_NICK_LENGTH, reservedFirst)

    /**
     * Whether [nick] may be a nick as it is: it shows whole, by the rule of `DisplayText`, so that two nicks can't
     * look the same and none can act on a terminal; it holds no byte that wasn't UTF-8; it has 1 to [MAX_NICK_LENGTH]
     * characters; it neither starts nor ends with a space; and it doesn't start with [reservedFirst].
     */
    fun isAllowed(nick: String): Boolean =
        nick.isNotEmpty() && isVisible(nick) && !Utf8.isLossy(nick) &&
            Characters.count(nick) <= MAX_NICK_LENGTH &&
            !nick.first().isWhitespace() && !nick.last().isWhitespace() && nick.first() != reservedFirst
}
