package io.github.dandidev.sshc.chat

/**
 * A person in the chat, with the events they haven't seen yet. It decides nothing: the chat does. [onEvents]
 * runs when the first event waits, so whoever shows them is told once however many follow.
 */
public class User internal constructor(
    /** The fingerprint of the key that identifies the person. */
    public val fingerprint: String,
    profile: Profile,
    joinId: String,
    private val onEvents: (User) -> Unit,
) {
    private val events = ArrayDeque<ChatEvent>()

    /** The nick and color, as the others see them now. */
    public var profile: Profile = profile
        internal set

    /** The room the person is in now; it stays when they log in again. */
    public var currentRoom: CurrentRoom = CurrentRoom.Main
        internal set

    /** The join the person is in the chat by now; only its own leave lets them go. */
    internal var joinId: String = joinId

    /** Returns the events not seen yet, oldest first, and empties the queue. */
    public fun takeEvents(): List<ChatEvent> = events.toList().also { events.clear() }

    /** Queues [event] until the person is shown it. */
    internal fun post(event: ChatEvent) {
        val wasEmpty = events.isEmpty()
        events.addLast(event)
        if (wasEmpty) onEvents(this)
    }
}
