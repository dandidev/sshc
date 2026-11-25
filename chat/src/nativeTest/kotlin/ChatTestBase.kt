package io.github.dandidev.sshc.chat

import kotlin.test.assertNotNull

/** What the tests of the chat share: a chat, a count of the signals it gave, and the commands every test applies. */
abstract class ChatTestBase {
    protected val signals = mutableMapOf<User, Int>()
    protected val chat = Chat(onEvents = { signals[it] = (signals[it] ?: 0) + 1 })

    /** Asks the chat to let [wantedNick] in with the key [fingerprint], and returns what it made of that. */
    protected fun tryJoin(wantedNick: String, fingerprint: String = "SHA256:$wantedNick"): Admission =
        chat.apply(ChatCommand.Join(fingerprint, wantedNick, NickColor.RED)) as Admission

    protected fun join(wantedNick: String, fingerprint: String = "SHA256:$wantedNick"): User {
        tryJoin(wantedNick, fingerprint)
        return assertNotNull(chat.userOrNull(fingerprint), wantedNick)
    }

    protected fun joined(wantedNick: String) = join(wantedNick).also { it.takeEvents() }

    protected fun say(user: User, text: String) = chat.apply(ChatCommand.Say(user.fingerprint, text))

    protected fun leave(user: User) = chat.apply(ChatCommand.LeaveChat(user.fingerprint))

    protected fun changeNick(user: User, wantedNick: String) = chat.apply(ChatCommand.ChangeNick(user.fingerprint, wantedNick))

    protected fun changeColor(user: User, color: NickColor) = chat.apply(ChatCommand.ChangeColor(user.fingerprint, color))
}
