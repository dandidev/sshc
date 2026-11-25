package io.github.dandidev.sshc.chat

/** What the chat made of a person who asked to come in: they are admitted, or refused for one of three reasons. */
public sealed interface Admission : CommandOutcome {
    /** The person is in the chat, as [nick]: their name as it is. */
    public data class Admitted(val nick: String) : Admission

    /** The wanted nick isn't a nick as it is, by the rule of [NickPolicy]. */
    public data object NickNotAllowed : Admission

    /** The key is in the chat already: one key is one person, who is in the chat once. */
    public data object AlreadyIn : Admission

    /** Someone in the chat has the nick [nick] that the name makes. */
    public data class NickTaken(val nick: String) : Admission
}
