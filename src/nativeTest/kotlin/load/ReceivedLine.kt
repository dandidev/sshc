package io.github.dandidev.sshc.load

import io.github.dandidev.sshc.TOO_MANY_MESSAGES

private val TERMINAL_CODE = Regex("\u001b\\[[0-9;]*[A-Za-z]")
private const val CARRIAGE_RETURN = '\r'
private const val NOTICE_PREFIX = "* "
private const val PRIVATE_MARK = '@'
private const val MARK_END = ' '
private const val NICK_SEPARATOR = ": "
private const val WELCOME_PREFIX = "Welcome, "
private const val WELCOME_SUFFIX = "! Type /help for commands."
private const val BACK_IN_MAIN_NOTICE = "* you are in #main"
private val WROTE_TO_YOU_NOTICE = Regex("""\* @(\S+) wrote to you$""")
private val ENTERED_PRIVATE_ROOM_NOTICE = Regex("""\* you are in @(\S+)$""")

/**
 * A chat message as a user's terminal shows it: who said it, and what, and whether it came from a private room,
 * where each line starts with the mark of the room: `@` and the other person.
 */
internal data class SpokenLine(val nick: String, val text: String, val isPrivate: Boolean = false)

/**
 * The message in a [line] the server sent, without the colors and the cursor moves around it, or null if
 * the line is a notice, a prompt or anything else.
 */
internal fun spokenLineOrNull(line: String): SpokenLine? {
    val visible = visibleTextOf(line)
    if (visible.startsWith(NOTICE_PREFIX)) return null
    val isPrivate = visible.startsWith(PRIVATE_MARK)
    val shown = if (isPrivate) visible.substringAfter(MARK_END, missingDelimiterValue = "") else visible
    val separator = shown.indexOf(NICK_SEPARATOR)
    if (separator <= 0) return null
    val text = shown.substring(separator + NICK_SEPARATOR.length)
    return if (text.isEmpty()) null else SpokenLine(shown.substring(0, separator), text, isPrivate)
}

/**
 * Whether [line] is the notice that the server refused a message of this bot for its message limit. It comes
 * behind the bot's prompt, on the same line, so it is looked for in what stands on the screen.
 */
internal fun isRefusalNotice(line: String): Boolean = TOO_MANY_MESSAGES in visibleTextOf(line)

/**
 * The nick of whoever wrote privately, if [line] is the notice that someone did, or null otherwise. The notice
 * comes to a user who is in another room, without the text, and may stand behind the user's prompt.
 */
internal fun noteWriterOrNull(line: String): String? =
    WROTE_TO_YOU_NOTICE.find(visibleTextOf(line))?.groupValues?.get(1)

/**
 * Whether [line] is the notice that the user is in `#main` again, after which the server shows the room's last
 * messages. It may stand behind the user's prompt.
 */
internal fun isBackInMainNotice(line: String): Boolean = BACK_IN_MAIN_NOTICE in visibleTextOf(line)

/**
 * The nick of the other person, if [line] is the notice that the user is in a private room with them now, which the
 * server shows when a private message or `/go` takes the user in, followed by the room's last lines; null otherwise.
 */
internal fun enteredPrivateRoomWithOrNull(line: String): String? =
    ENTERED_PRIVATE_ROOM_NOTICE.find(visibleTextOf(line))?.groupValues?.get(1)

/**
 * The nick the server gave the user in its welcome, or null if [line] isn't the welcome. It can differ from
 * the SSH username, when someone else already has that nick.
 */
internal fun welcomedNickOrNull(line: String): String? {
    val visible = visibleTextOf(line)
    if (!visible.startsWith(WELCOME_PREFIX) || !visible.endsWith(WELCOME_SUFFIX)) return null
    return visible.removePrefix(WELCOME_PREFIX).removeSuffix(WELCOME_SUFFIX)
}

// What stands on the screen is what follows the last return: the server goes to the start of the line before
// it writes.
private fun visibleTextOf(line: String) =
    line.trimEnd(CARRIAGE_RETURN).substringAfterLast(CARRIAGE_RETURN).replace(TERMINAL_CODE, "")
