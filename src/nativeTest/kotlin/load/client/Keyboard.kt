package io.github.dandidev.sshc.load.client

/** What a person types in the chat: the lines a client sends. It never waits for the server. */
internal interface Keyboard {
    /** Sends [text] as a line typed in the room. */
    fun say(text: String)

    /** Asks to leave, as `/quit`. */
    fun quit()
}
