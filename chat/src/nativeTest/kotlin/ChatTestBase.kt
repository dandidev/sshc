package io.github.dandidev.sshc.chat

import kotlin.test.assertNotNull

/** What the tests of the chat share: a chat, a count of the signals it gave, and the commands every test applies. */
abstract class ChatTestBase {
    protected val signals = mutableMapOf<User, Int>()
    protected val chat = Chat(onEvents = { signals[it] = (signals[it] ?: 0) + 1 })
    private var joins = 0

    protected fun join(username: String, fingerprint: String = "SHA256:$username"): User {
        chat.apply(ChatCommand.Join(fingerprint, username, "join#${++joins}", NickColor.RED))
        return assertNotNull(chat.userOrNull(fingerprint), username)
    }

    protected fun joined(username: String) = join(username).also { it.takeEvents() }

    protected fun say(user: User, text: String) = chat.apply(ChatCommand.Say(user.fingerprint, text))

    protected fun leave(user: User, joinId: String = user.joinId) = chat.apply(ChatCommand.LeaveChat(user.fingerprint, joinId))

    protected fun changeNick(user: User, wanted: String) = chat.apply(ChatCommand.ChangeNick(user.fingerprint, wanted))

    protected fun changeColor(user: User, name: String) = chat.apply(ChatCommand.ChangeColor(user.fingerprint, name, NickColor.PINK))
}
