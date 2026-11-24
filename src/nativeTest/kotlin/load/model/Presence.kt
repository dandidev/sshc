package io.github.dandidev.sshc.load.model

/**
 * Who is in the chat and who hears what they say, by the chat's rule: a line goes to everyone else in the chat.
 * Chat thread only.
 */
internal class Presence {
    private val inChat = mutableSetOf<String>()

    /** Puts [client] in the chat. */
    fun joined(client: String) {
        require(client !in inChat) { "$client is in the chat already" }
        inChat += client
    }

    /** Takes [client] out of the chat. */
    fun left(client: String) {
        inChat -= client
    }

    /** Returns who hears what [sender] says, or null if [sender] is not in the chat, which takes no line from it. */
    fun hearersOf(sender: String): Set<String>? = if (sender in inChat) inChat - sender else null
}
