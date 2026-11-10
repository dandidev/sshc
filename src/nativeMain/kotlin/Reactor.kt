package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.User
import io.github.dandidev.sshc.ssh.SshClient
import io.github.dandidev.sshc.ssh.SshServer
import kotlin.time.Duration

// How often to check what gives no signal: dropped sockets, deadlines and output that had no room.
internal const val HOUSEKEEPING_INTERVAL_MS = 500L
private const val POLL_WITHOUT_WAITING = 0

// The messages a user may send to the room: a burst, then a steady rate.
const val MESSAGE_BURST = 8
const val MESSAGES_PER_SECOND = 1.0

/**
 * The event loop, and the one thread that owns all libssh sessions and all chat state.
 *
 * Keeping everything on this thread means none of it needs locks. It only schedules: the logins and the
 * users do their own work in the [server] and the [chat]. A client whose login is done becomes a user here;
 * a user who left is logged and closed here.
 */
internal class Reactor(
    private val chat: Chat,
    private val server: SshServer,
    private val logQueue: LogQueue,
    private val clock: () -> Duration,
    private val tryConsumeShutdownRequest: () -> Boolean,
) {
    // Every user, with the IP their client connects from, which only the log needs.
    private val users = mutableMapOf<User, String>()
    private val usersWithInput = ArrayDeque<User>()
    private val usersWithEvents = ArrayDeque<User>()
    private var lastHousekeeping = clock()

    /** Runs on the reactor thread until shutdown is requested. */
    fun run() {
        var hasMoreWork = false
        while (true) {
            // Sending can run the poll, so signals can have arrived since they were last served.
            val hasWork = hasMoreWork || usersWithInput.isNotEmpty() || usersWithEvents.isNotEmpty()
            server.waitForActivity(if (hasWork) POLL_WITHOUT_WAITING else untilHousekeeping())
            if (tryConsumeShutdownRequest()) break

            server.advanceLogins().forEach(::letIn)
            hasMoreWork = server.hasMoreLoginWork
            serveInputs()                  // before events, so the others see a departure at once
            serveEvents()
            if (untilHousekeeping() == 0) doHousekeeping()
        }

        shutdown()
    }

    // A refused name leaves at once, and is logged and closed like any other departure.
    private fun letIn(client: SshClient) {
        val messageTokens = TokenBucket(MESSAGE_BURST, MESSAGES_PER_SECOND, clock())
        val user = chat.join(
            client.username, client.fingerprint, SshConnection(client),
            tryTakeMessage = { messageTokens.tryTake(clock()) },
            onEvents = usersWithEvents::add,
        )
        users[user] = client.clientIp
        if (user.hasLeft) {
            closeIfLeft(user)
            return
        }
        client.listen(onInput = { usersWithInput += user }) // after the welcome, which comes first
    }

    // Only those signalled before this started, as in serveEvents.
    private fun serveInputs() {
        repeat(usersWithInput.size) {
            val user = usersWithInput.removeFirst()
            if (!user.isClosed) {
                user.processInput()
                user.sendOutput()
                closeIfLeft(user)
            }
        }
    }

    // Only those signalled before this started: sending can't add to this round.
    private fun serveEvents() {
        repeat(usersWithEvents.size) {
            val user = usersWithEvents.removeFirst()
            if (!user.hasLeft) {
                user.deliver()
                user.sendOutput()
            }
        }
    }

    private fun closeIfLeft(user: User) {
        user.refresh()
        if (!user.hasLeft) return
        val clientIp = users.getValue(user)
        user.leaveReason?.toDropReasonOrNull()?.let { logQueue.enqueueDrop(clientIp, it) }
        user.close()
        users.remove(user)
    }

    private fun untilHousekeeping(): Int {
        val elapsed = (clock() - lastHousekeeping).inWholeMilliseconds
        return (HOUSEKEEPING_INTERVAL_MS - elapsed).coerceAtLeast(0).toInt()
    }

    private fun doHousekeeping() {
        lastHousekeeping = clock()
        for (user in users.keys.toList()) {
            user.sendOutput()
            closeIfLeft(user)
        }
    }

    private fun shutdown() {
        users.keys.forEach(User::shutDown)
        users.clear()
        logQueue.enqueue("Reactor stopped.")
    }
}
