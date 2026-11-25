package io.github.dandidev.sshc.chat

/** What the chat made of a wish for another nick: the nick changed, or it stays for one of three reasons. */
public sealed interface Renaming : CommandOutcome {
    /** The nick the person had when the chat decided. */
    public val oldNick: String

    /** The person is called [newNick] now. */
    public data class Renamed(override val oldNick: String, val newNick: String) : Renaming

    /** Someone else has the wanted nick. */
    public data class NickTaken(override val oldNick: String) : Renaming

    /** The wanted nick isn't a nick as it is, by the rule of [NickPolicy]. */
    public data class NickNotAllowed(override val oldNick: String) : Renaming

    /** The wanted nick is the one the person has. */
    public data class Unchanged(override val oldNick: String) : Renaming
}
