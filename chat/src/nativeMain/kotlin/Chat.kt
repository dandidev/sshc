package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.chat.internal.Room

private const val RANDOM_COLOR = "random"

/**
 * The chat: its users, its rooms and the rules for the whole chat (allowed names, free nicks, colors). A
 * deterministic state machine: [apply] is the only way to change it. [onEvents] runs when events start waiting
 * for a user. Reactor thread only.
 */
public class Chat(private val onEvents: (User) -> Unit) {
    private val mainRoom = Room(RoomId.Main)
    private val privateRooms = mutableMapOf<RoomId.Private, Room>()
    private val users = mutableMapOf<String, User>() // by fingerprint: one user per key

    /** Returns the user with the key [fingerprint], or null if they aren't in the chat. */
    public fun userOrNull(fingerprint: String): User? = users[fingerprint]

    /** Returns the private room [id], or null if it isn't open. */
    internal fun privateRoomOrNull(id: RoomId.Private): Room? = privateRooms[id]

    /** Applies [command]; a command about someone not in the chat, or a join with a refused name, changes nothing. */
    public fun apply(command: ChatCommand) {
        when (command) {
            is ChatCommand.Join -> join(command)
            is ChatCommand.Say -> users[command.fingerprint]?.let { say(it, command.text) }
            is ChatCommand.SayTo -> users[command.fingerprint]?.let { sayTo(it, command.nick, command.text) }
            is ChatCommand.GoToMain -> users[command.fingerprint]?.let(::goToMain)
            is ChatCommand.GoToPrivate -> users[command.fingerprint]?.let { goToPrivate(it, command.nick) }
            is ChatCommand.ChangeNick -> users[command.fingerprint]?.let { changeNick(it, command.wanted) }
            is ChatCommand.ChangeColor -> users[command.fingerprint]?.let { changeColor(it, command.name, command.randomColor) }
            is ChatCommand.LeaveChat -> users[command.fingerprint]?.takeIf { it.joinId == command.joinId }?.let(::leave)
        }
    }

    // A known key gets its user back, and only that user is welcomed; anyone else joins as a new user with a
    // unique nick.
    private fun join(command: ChatCommand.Join) {
        if (!NickPolicy.isValidName(command.username)) return
        val known = users[command.fingerprint]
        if (known != null) {
            known.joinId = command.joinId
            known.post(ChatEvent.Welcome(known.profile))
            return
        }
        val nick = NickPolicy.uniqueNick(NickPolicy.cleanNick(command.username, command.fingerprint), ::isTaken)
        val user = User(command.fingerprint, Profile(nick, command.color), command.joinId, onEvents)
        users[command.fingerprint] = user
        user.post(ChatEvent.Welcome(user.profile))
        mainRoom.add(user)
        refreshOthers(user)
    }

    // A line goes to the room the user is in: #main, or the private room of the two.
    private fun say(user: User, text: String) {
        when (val current = user.currentRoom) {
            CurrentRoom.Main -> mainRoom.say(user, text)
            is CurrentRoom.Private -> {
                val other = users[current.room.otherThan(user.fingerprint)]
                if (other == null) user.post(ChatEvent.NotHere(current.other.nick)) else sendPrivately(user, other, text)
            }
        }
    }

    private fun sayTo(sender: User, nick: String, text: String) {
        val recipient = userCalled(nick)
        when {
            recipient == null -> sender.post(ChatEvent.NotHere(nick))
            recipient === sender -> sender.post(ChatEvent.NotToYourself)
            else -> sendPrivately(sender, recipient, text)
        }
    }

    // The room of the two opens with the first line, and takes back whoever had left it. Whoever is in it gets the
    // line itself, whoever is elsewhere a notice.
    private fun sendPrivately(sender: User, recipient: User, text: String) {
        val id = RoomId.between(sender.fingerprint, recipient.fingerprint)
        val room = privateRooms.getOrPut(id) { Room(id) }
        room.addQuietly(sender)
        room.addQuietly(recipient)
        val said = ChatEvent.Said(sender.profile, text)
        room.remember(said)
        recipient.post(if (recipient.currentRoom.id == id) said else ChatEvent.PrivateNotice(sender.profile, sender.fingerprint))
    }

    private fun goToMain(user: User) {
        if (user.currentRoom == CurrentRoom.Main) return
        user.currentRoom = CurrentRoom.Main
        mainRoom.add(user)
        showRoom(user, mainRoom)
    }

    // Going to a private room takes the user out of #main, and a room they had left takes them back.
    private fun goToPrivate(user: User, nick: String) {
        val other = userCalled(nick)
        if (other == null) return user.post(ChatEvent.NotHere(nick))
        if (other === user) return user.post(ChatEvent.NotToYourself)
        val id = RoomId.between(user.fingerprint, other.fingerprint)
        val room = privateRooms[id] ?: return user.post(ChatEvent.NoConversation(nick))
        if (user.currentRoom.id == id) return
        room.addQuietly(user)
        mainRoom.remove(user)
        user.currentRoom = CurrentRoom.Private(id, other.profile)
        showRoom(user, room)
    }

    private fun showRoom(user: User, room: Room) {
        user.post(ChatEvent.WentTo(user.currentRoom))
        for (said in room.history) user.post(said)
    }

    private fun changeNick(user: User, wanted: String) {
        val old = user.profile.nick
        val clean = NickPolicy.cleanNick(wanted, user.fingerprint)
        when {
            clean == old -> {}
            isTaken(clean, ignoring = user) -> user.post(ChatEvent.NickTaken(clean))
            else -> {
                user.profile = user.profile.copy(nick = clean)
                refreshOthers(user)
                // Each user is in one room at a time, so each hears of it once.
                val renamed = ChatEvent.Renamed(old, user.fingerprint, user.profile)
                for (room in allRooms) if (user in room.users) room.announce(renamed)
            }
        }
    }

    private fun changeColor(user: User, name: String, randomColor: NickColor) {
        val color = if (name.equals(RANDOM_COLOR, ignoreCase = true)) randomColor else NickColor.namedOrNull(name)
        if (color == null) {
            user.post(ChatEvent.UnknownColor(NickColor.entries.map { it.label }))
        } else {
            user.profile = user.profile.copy(color = color)
            refreshOthers(user)
            user.post(ChatEvent.ColorSet(name))
        }
    }

    private fun leave(user: User) {
        users.remove(user.fingerprint)
        for (room in allRooms) room.remove(user)
        privateRooms.values.removeAll { it.users.isEmpty() }
    }

    // The prompt of whoever is in a private room with [user] shows the nick and color the user has now.
    private fun refreshOthers(user: User) {
        for (other in users.values) {
            val current = other.currentRoom as? CurrentRoom.Private ?: continue
            if (current.room.otherThan(other.fingerprint) == user.fingerprint) other.currentRoom = current.copy(other = user.profile)
        }
    }

    private val allRooms: List<Room> get() = listOf(mainRoom) + privateRooms.values

    private fun userCalled(nick: String) = users.values.firstOrNull { it.profile.nick.equals(nick, ignoreCase = true) }

    private fun isTaken(nick: String) = isTaken(nick, ignoring = null)

    private fun isTaken(nick: String, ignoring: User?) =
        users.values.any { it !== ignoring && it.profile.nick.equals(nick, ignoreCase = true) }
}
