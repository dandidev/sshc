package io.github.dandidev.sshc.load.client

/** A keyboard that only notes what was typed, in order, as `say hi` and `quit`. */
internal class FakeKeyboard : Keyboard {
    val sent = mutableListOf<String>()

    override fun say(text: String) {
        sent += "say $text"
    }

    override fun quit() {
        sent += "quit"
    }
}
