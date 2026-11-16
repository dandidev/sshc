package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.chat.internal.Room

private const val RANDOM_COLOR = "random"

/** Most private rooms a user may belong to; a room someone else opens with them is not refused. */
internal const val MAX_PRIVATE_ROOMS_PER_USER = 10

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
            is ChatCommand.LeaveRoom -> users[command.fingerprint]?.let { leaveRoom(it, command.nick) }
            is ChatCommand.DeleteRoom -> users[command.fingerprint]?.let { deleteRoom(it, command.nick) }
            is ChatCommand.ListRooms -> users[command.fingerprint]?.let(::listRooms)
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
                // The other is in the chat, as a room closes when one of its two people leaves it.
                val other = users[current.room.otherThan(user.fingerprint)] ?: return
                sendPrivately(user, other, text)
            }
        }
    }

    private fun sayTo(sender: User, nick: String, text: String) {
        val recipient = userCalled(nick)
        when {
            recipient == null -> sender.post(ChatEvent.NotHere(nick))
            recipient === sender -> sender.post(ChatEvent.NotToYourself)
            else -> {
                val open = sendPrivately(sender, recipient, text) ?: return
                if (sender.currentRoom.id != open.id) enterPrivateRoom(sender, recipient, open.id, open.room)
            }
        }
    }

    // The room of the two opens with the first line, and takes back whoever had left it. Whoever is in it gets the
    // line itself, whoever is elsewhere a notice. A sender who would join one room too many is refused, and told;
    // the recipient is not, as it isn't their doing. Returns the room, or null if the line was refused.
    private fun sendPrivately(sender: User, recipient: User, text: String): OpenRoom? {
        val id = RoomId.between(sender.fingerprint, recipient.fingerprint)
        val existing = privateRooms[id]
        if ((existing == null || sender !in existing.users) && hasMostRooms(sender)) {
            sender.post(ChatEvent.TooManyConversations)
            return null
        }
        val room = existing ?: Room(id).also { privateRooms[id] = it }
        room.addQuietly(sender)
        room.addQuietly(recipient)
        val said = ChatEvent.Said(sender.profile, text, partner = recipient.profile)
        room.remember(said)
        // The room keeps the line as its sender sees it; the recipient sees the sender as the other person.
        recipient.post(if (recipient.currentRoom.id == id) said.copy(partner = sender.profile) else ChatEvent.PrivateNotice(sender.profile, sender.fingerprint))
        return OpenRoom(recipient, id, room)
    }

    private fun goToMain(user: User) {
        if (user.currentRoom == CurrentRoom.Main) return
        sendBackToMain(user)
    }

    // Going to a private room takes the user out of #main, and a room they had left takes them back.
    private fun goToPrivate(user: User, nick: String) {
        val (other, id, room) = openRoomWith(user, nick) ?: return
        if (user.currentRoom.id == id) return
        if (user !in room.users && hasMostRooms(user)) return user.post(ChatEvent.TooManyConversations)
        enterPrivateRoom(user, other, id, room)
    }

    // The user belongs to the room, is out of #main, and is shown the room's last lines.
    private fun enterPrivateRoom(user: User, other: User, id: RoomId.Private, room: Room) {
        room.addQuietly(user)
        mainRoom.remove(user)
        user.currentRoom = CurrentRoom.Private(id, other.profile)
        showRoom(user, room)
    }

    // The other, if they are in the room, is told; the user, if they were in it, is back in #main. The room is gone
    // once nobody belongs to it.
    private fun leaveRoom(user: User, nick: String) {
        val (other, id, room) = openRoomWith(user, nick) ?: return
        if (user !in room.users) return user.post(ChatEvent.NoConversation(nick))
        val wasInIt = user.currentRoom.id == id
        room.removeQuietly(user)
        user.post(ChatEvent.YouLeftConversation(other.profile))
        if (other in room.users) other.post(ChatEvent.ConversationLeft(user.profile))
        if (wasInIt) sendBackToMain(user)
        if (room.users.isEmpty()) privateRooms.remove(id)
    }

    // The room is gone for both: whoever was in it is back in #main, and the other, if they belonged to it, is told.
    private fun deleteRoom(user: User, nick: String) {
        val (other, id, room) = openRoomWith(user, nick) ?: return
        privateRooms.remove(id)
        user.post(ChatEvent.YouDeletedConversation(other.profile))
        if (user.currentRoom.id == id) sendBackToMain(user)
        if (other in room.users) {
            other.post(ChatEvent.ConversationDeleted(user.profile))
            if (other.currentRoom.id == id) sendBackToMain(other)
        }
    }

    private fun hasMostRooms(user: User) = privateRooms.values.count { user in it.users } >= MAX_PRIVATE_ROOMS_PER_USER

    private fun listRooms(user: User) {
        val conversations = mutableListOf<Conversation>()
        for ((id, room) in privateRooms) {
            if (user !in room.users) continue
            val other = users[id.otherThan(user.fingerprint)] ?: continue // see closeRoomsOf
            conversations += Conversation(other.profile, user.currentRoom.id == id)
        }
        user.post(ChatEvent.Rooms(user.currentRoom == CurrentRoom.Main, conversations))
    }

    // Joins #main again, as it is announced, and shows its last messages.
    private fun sendBackToMain(user: User) {
        user.currentRoom = CurrentRoom.Main
        mainRoom.add(user)
        showRoom(user, mainRoom)
    }

    private data class OpenRoom(val other: User, val id: RoomId.Private, val room: Room)

    // The private room of [user] with the user called [nick]; if there is none, [user] is told why: nobody is called
    // so, it is themself, or the two have no room.
    private fun openRoomWith(user: User, nick: String): OpenRoom? {
        val other = userCalled(nick)
        if (other == null) {
            user.post(ChatEvent.NotHere(nick))
            return null
        }
        if (other === user) {
            user.post(ChatEvent.NotToYourself)
            return null
        }
        val id = RoomId.between(user.fingerprint, other.fingerprint)
        val room = privateRooms[id]
        if (room == null) {
            user.post(ChatEvent.NoConversation(nick))
            return null
        }
        return OpenRoom(other, id, room)
    }

    private fun showRoom(user: User, room: Room) {
        user.post(ChatEvent.WentTo(user.currentRoom))
        // Every line of a private room is shown with the same other person in front, whoever said it.
        val partner = (user.currentRoom as? CurrentRoom.Private)?.other
        for (said in room.history) user.post(if (partner != null) said.copy(partner = partner) else said)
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
        mainRoom.remove(user)
        closeRoomsOf(user)
    }

    // Every private room of the person closes, the ones they had left too, so that no room is left with someone who
    // can't be reached by a nick: whoever still belongs to it is told, and is back in #main if they were in it.
    private fun closeRoomsOf(user: User) {
        for ((id, room) in privateRooms.filterKeys { it.includes(user.fingerprint) }) {
            privateRooms.remove(id)
            for (member in room.users) {
                if (member === user) continue
                member.post(ChatEvent.ConversationClosed(user.profile))
                if (member.currentRoom.id == id) sendBackToMain(member)
            }
        }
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
