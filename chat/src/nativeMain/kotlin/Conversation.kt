package io.github.dandidev.sshc.chat

/**
 * One private room of a user as `/rooms` lists it: [other] is the person on the other side as they appear now, and
 * [isCurrent] whether the user is in it.
 */
public data class Conversation(val other: Profile, val isCurrent: Boolean)
