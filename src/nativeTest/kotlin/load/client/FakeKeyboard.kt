package io.github.dandidev.sshc.load.client

/** A keyboard that only notes what was typed, in order, as `say hi`, `private bob hi`, `go main`, `go @bob` and `quit`. */
internal class FakeKeyboard : Keyboard {
    val sent = mutableListOf<String>()

    override fun say(text: String) {
        sent += "say $text"
    }

    override fun sayPrivately(nick: String, text: String) {
        sent += "private $nick $text"
    }

    override fun goToMain() {
        sent += "go main"
    }

    override fun goToPrivate(nick: String) {
        sent += "go @$nick"
    }

    override fun quit() {
        sent += "quit"
    }
}
