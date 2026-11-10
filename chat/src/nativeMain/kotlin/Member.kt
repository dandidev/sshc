package io.github.dandidev.sshc.chat

/**
 * A person in the chat: who they are, how they appear, and what they haven't seen yet.
 *
 * It exists so that the chat and its room can address a person without knowing how they're connected, or
 * how what they see is shown. It knows no limits and checks nothing: the chat decides, the member only
 * holds. Its events wait here until they're taken, and [onEvents] runs when the first one arrives, so that
 * whoever shows them is told once however many follow.
 */
public class Member internal constructor(
    /** The fingerprint of the key that identifies the person. */
    public val fingerprint: String,
    profile: Profile,
    private val onEvents: (Member) -> Unit,
) {
    private val events = ArrayDeque<ChatEvent>()

    /** The person's nick and color, as the others see them now. */
    public var profile: Profile = profile
        internal set

    /** Returns the events the person hasn't seen yet, oldest first, and empties the queue. */
    public fun takeEvents(): List<ChatEvent> = events.toList().also { events.clear() }

    /** Queues [event] until the person is shown it. */
    internal fun post(event: ChatEvent) {
        val wasEmpty = events.isEmpty()
        events.addLast(event)
        if (wasEmpty) onEvents(this)
    }
}
