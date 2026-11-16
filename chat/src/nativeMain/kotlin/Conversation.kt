package io.github.dandidev.sshc.chat

/**
 * One private room of a user as `/rooms` lists it: [other] is the person on the other side as they appear now, or null
 * if they aren't in the chat, when only their key [otherFingerprint] is left to tell them by; [isCurrent] is whether
 * the user is in it.
 */
public data class Conversation(val otherFingerprint: String, val other: Profile?, val isCurrent: Boolean)
