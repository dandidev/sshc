package io.github.dandidev.sshc.load

import io.github.dandidev.sshc.TestClient

// A line ends with a line feed, or, when the server put it above the line being typed, with the restore
// of the cursor that takes the user back there.
private val LINE_END = Regex("\n|\u001b8")
private const val ENTER = "\r"
private const val QUIT = "/quit"
private const val GO_MAIN = "/go #main"

/**
 * One bot's connection: says what it is told to, and hands on each whole line that arrives.
 *
 * It reads the nick from the server's welcome, since the server may give another nick than the username:
 * only with it can the bot's messages be told apart from those of a person with a similar name. It never
 * waits for the server, so one thread can serve every bot.
 *
 * @property number which bot this is in the run.
 */
internal class LoadClient(val number: Int, private val connection: TestClient) {
    private val partialLine = StringBuilder()

    /** The nick the server gave this bot in its welcome, or null before the welcome has arrived. */
    var nick: String? = null
        private set

    /** Whether the connection still lives. */
    var isConnected = true
        private set

    /** Whether the bot is in the room and can be expected to get its messages. */
    val isPresent: Boolean get() = isConnected && nick != null

    /** The socket to wait on. */
    val socketFd: Int get() = connection.socketFd

    /** Sends [text] as a line typed in the chat. */
    fun say(text: String) = connection.send(text + ENTER)

    /**
     * Sends [text] as a private message to the user with the nick [partnerNick]: it opens their room if there is
     * none, and takes this bot into it, out of the room.
     */
    fun sayPrivately(partnerNick: String, text: String) = say("@$partnerNick $text")

    /** Goes back to the room, as a user typing `/go #main`; the server shows the room's last messages again. */
    fun goToMain() = say(GO_MAIN)

    /** Asks to leave, as a user typing `/quit`. */
    fun quit() = say(QUIT)

    /** Gives [onLine] each whole line that has arrived, and notes the welcome and the end of the connection. */
    fun receiveAvailable(onLine: (String) -> Unit) {
        while (isConnected) {
            val bytes = connection.takeAvailableOrNull()
            if (bytes == null) isConnected = false
            if (bytes == null || bytes.isEmpty()) break
            partialLine.append(bytes.decodeToString()) // a character cut in two only spoils that text
        }
        val ends = LINE_END.findAll(partialLine).toList()
        if (ends.isEmpty()) return
        val end = ends.last().range.last + 1
        for (line in partialLine.substring(0, ends.last().range.first).split(LINE_END)) {
            if (nick == null) nick = welcomedNickOrNull(line)
            onLine(line)
        }
        partialLine.deleteRange(0, end)
    }
}
