package io.github.dandidev.sshc.house

/**
 * A [guest] whose join the club hasn't answered yet, waiting at the [Reception] as [waiting] says: not in the house, so
 * they have no butler, and what they type is dropped. Reactor thread only.
 */
internal class PendingGuest(
    val guest: Guest,
    val waiting: Waiting,
)
