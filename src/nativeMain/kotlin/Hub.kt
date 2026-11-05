package io.github.dandidev.sshc

private const val RANDOM_COLOR = "random"

/**
 * The chat room: who is in it, and which events each member gets.
 *
 * It holds the room's rules, such as unique nicks, apart from terminals and SSH, so it can be tested alone.
 */
internal class Hub {
    private val members = mutableSetOf<ChatUser>()

    /** Adds [user], with a suffix on their nick if it's taken, and tells everyone. */
    fun join(user: ChatUser) {
        val nick = findUniqueNick(user.profile.nick, ::isTaken)
        user.profile = user.profile.copy(nick = nick)
        members += user
        user.post(ChatEvent.Welcome(user.profile))
        broadcast(ChatEvent.Joined(user.profile, user.fingerprint), except = user)
    }

    /** Removes [user] and tells the others. Does nothing if they're not in the room. */
    fun leave(user: ChatUser) {
        if (members.remove(user)) broadcast(ChatEvent.Left(user.profile, user.fingerprint))
    }

    /** Passes [text] from [user] to everyone else. */
    fun say(user: ChatUser, text: String) {
        broadcast(ChatEvent.Said(user.profile, text), except = user)
    }

    /** Renames [user] to a cleaned-up [wanted], unless someone else has that name. */
    fun changeNick(user: ChatUser, wanted: String) {
        val old = user.profile.nick
        val clean = cleanNick(wanted, user.fingerprint)
        when {
            clean == old -> {} // no change
            isTaken(clean, ignoring = user) -> user.post(ChatEvent.NickTaken(clean))
            else -> {
                user.profile = user.profile.copy(nick = clean)
                broadcast(ChatEvent.Renamed(old, user.fingerprint, user.profile))
            }
        }
    }

    /** Sets the color of [user] to the one called [name], or to a random one if [name] says so. */
    fun changeColor(user: ChatUser, name: String) {
        val color = if (name.equals(RANDOM_COLOR, ignoreCase = true)) ChatColor.entries.random() else ChatColor.namedOrNull(name)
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
