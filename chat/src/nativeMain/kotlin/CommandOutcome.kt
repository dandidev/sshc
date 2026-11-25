package io.github.dandidev.sshc.chat

/**
 * What [Chat.apply] answers a command with, given at the moment it decides, so that whoever asked learns what became
 * of the command without reading anyone's events.
 */
public sealed interface CommandOutcome {
    /** The command was carried out, and there is nothing more to tell of it. */
    public data object Applied : CommandOutcome

    /** The command is about someone who isn't in the chat, so it changed nothing. */
    public data object NotInChat : CommandOutcome
}
