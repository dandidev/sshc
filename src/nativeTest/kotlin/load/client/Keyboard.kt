package io.github.dandidev.sshc.load.client

/** What a person types in the chat: the lines a client sends. It never waits for the server. */
internal interface Keyboard {
    /** Sends [text] as a line typed in the room the client is in. */
    fun say(text: String)

    /** Sends [text] as a private message to the user with the nick [nick]. */
    fun sayPrivately(nick: String, text: String)

    /** Goes back to the main room, as `/go #main`. */
    fun goToMain()

    /** Goes to the private room with the user with the nick [nick], as `/go @nick`. */
    fun goToPrivate(nick: String)

    /** Asks to leave, as `/quit`. */
    fun quit()
}
