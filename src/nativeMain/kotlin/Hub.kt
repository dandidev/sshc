package io.github.dandidev.sshc

private const val RANDOM_COLOR = "random"

/**
 * The chat room: who is in it, and which events each member gets.
 *
 * It holds the room's rules, such as unique nicks, apart from terminals and SSH, so it can be tested alone.
 */
class Hub {
    private val members = mutableSetOf<ChatUser>()

    fun join(user: ChatUser) {
        val nick = uniqueNick(user.profile.nick, ::isTaken)
        user.profile = user.profile.copy(nick = nick)
        members += user
        user.post(ChatEvent.Welcome(user.profile))
        broadcast(ChatEvent.Joined(user.profile, user.id), except = user)
    }

    fun leave(user: ChatUser) {
        if (members.remove(user)) broadcast(ChatEvent.Left(user.profile, user.id))
    }

    fun say(user: ChatUser, text: String) {
        broadcast(ChatEvent.Said(user.profile, text), except = user)
    }

    fun changeNick(user: ChatUser, wanted: String) {
        val old = user.profile.nick
        val clean = cleanNick(wanted, user.id)
        when {
            clean == old -> {} // no change
            isTaken(clean, ignoring = user) -> user.post(ChatEvent.NickTaken(clean))
            else -> {
                user.profile = user.profile.copy(nick = clean)
                broadcast(ChatEvent.Renamed(old, user.id, user.profile))
            }
        }
    }

    fun changeColor(user: ChatUser, name: String) {
        val color = if (name.equals(RANDOM_COLOR, ignoreCase = true)) ChatColor.entries.random() else ChatColor.named(name)
        if (color == null) {
            user.post(ChatEvent.UnknownColor(ChatColor.entries.map { it.label }))
        } else {
            user.profile = user.profile.copy(color = color)
            user.post(ChatEvent.ColorSet(name))
        }
    }

    private fun isTaken(nick: String) = isTaken(nick, ignoring = null)

    private fun isTaken(nick: String, ignoring: ChatUser?) =
        members.any { it !== ignoring && it.profile.nick.equals(nick, ignoreCase = true) }

    private fun broadcast(event: ChatEvent, except: ChatUser? = null) {
        for (member in members) if (member !== except) member.post(event)
    }
}
