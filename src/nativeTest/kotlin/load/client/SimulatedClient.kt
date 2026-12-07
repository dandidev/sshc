package io.github.dandidev.sshc.load.client

import io.github.dandidev.sshc.load.script.ClientScript
import io.github.dandidev.sshc.load.script.Step
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** How long a client gets to see its welcome after its login; the server's login timeout is shorter. */
internal val WELCOME_WAIT = 10.seconds

/** How long a client that has quit gets to see the connection close, which the server does at once. */
internal val QUIT_WAIT = 3.seconds

private const val NO_WELCOME = "no welcome after the login"

// How often a client that is held back from quitting asks again.
private val QUIT_RECHECK = 100.milliseconds

/** How many times a client whose connection was lost tries to log in again, [REJOIN_PAUSE] apart, before it gives up. */
internal const val REJOIN_TRIES = 10

/** The pause between two logins of a client whose connection was lost. */
internal val REJOIN_PAUSE = 2.seconds

private sealed interface Phase {
    data object Ready : Phase
    data class Waiting(val until: Duration) : Phase
    data object LoggingIn : Phase
    data class AwaitingWelcome(val deadline: Duration) : Phase
    data class Closing(val deadline: Duration) : Phase
    data class Rejoining(val at: Duration) : Phase
    data object Finished : Phase
    data object Failed : Phase
}

// A client logging in again after its connection was lost: the logins it has tried, and the phase it goes back to.
private class Rejoin(val resumed: Phase) {
    var tries = 0
}

/**
 * One client playing its [script]: it goes through the steps as time passes, over the keyboard and the link the run gives
 * it once the login is done, and tells [onEvent] what it did, so that nothing else has to watch it. It never waits and
 * never closes a link; the run does. A write waits for the [pacer]. A wait counts from the end of the step
 * before, which for a wait is the time it was due, so a late call keeps the script's schedule and the waits that
 * follow pass at once. Chat thread only.
 *
 * A client whose connection ends by itself logs in again, its next login, and goes on with its script where it was; if
 * [REJOIN_TRIES] logins fail it gives up.
 *
 * [requestLogin] asks the run to log this client in, for the how-manieth time it says, from 0; the answer comes as
 * [loggedIn] or [loginFailed].
 * [mayQuit] says whether the client may quit at a time: the run holds the quits at the end until what was said has
 * arrived.
 */
internal class SimulatedClient(
    private val script: ClientScript,
    private val pacer: WritePacer,
    private val requestLogin: (login: Int) -> Unit,
    private val onEvent: (ClientEvent) -> Unit,
    private val mayQuit: (Duration) -> Boolean = { true },
) {
    private val name = script.name
    private var index = 0
    private var stepEndedAt = Duration.ZERO
    private var phase: Phase = Phase.Ready
    private var keyboard: Keyboard? = null
    private var link: Link? = null
    private var logins = 0
    private var rejoin: Rejoin? = null

    /** Whether the client has done all its steps or cannot go on. */
    val isDone: Boolean get() = phase == Phase.Finished || phase == Phase.Failed

    /** Tells the client that its login is done and [keyboard] and [link] are its own, at [now]. */
    fun loggedIn(keyboard: Keyboard, link: Link, now: Duration) {
        this.keyboard = keyboard
        this.link = link
        phase = Phase.AwaitingWelcome(now + WELCOME_WAIT)
    }

    /** Tells the client that its login failed, for [reason], at [now]. */
    fun loginFailed(reason: String, now: Duration) {
        val rejoin = rejoin
        if (rejoin == null) fail(FailureKind.LOGIN, reason) else rejoinLater(rejoin, reason, now)
    }

    /** Does what is due at [now]: as many steps as can be done without waiting. */
    fun advance(now: Duration) {
        while (true) {
            if (isLost()) lose(now)
            val moved = when (val current = phase) {
                Phase.Ready -> startNextStep(now)
                is Phase.Waiting -> (now >= current.until).also { if (it) finishStep(current.until) }
                Phase.LoggingIn, Phase.Finished, Phase.Failed -> false
                is Phase.Rejoining -> (now >= current.at).also { if (it) logIn() }
                is Phase.AwaitingWelcome -> awaitWelcome(current, now)
                is Phase.Closing -> awaitClose(current, now)
            }
            if (!moved) return
        }
    }

    // A link that ended by itself, not by a step of the script.
    private fun isLost() = link?.let { !it.isConnected } == true && phase !is Phase.Closing && !isDone

    private fun forgetLine() {
        keyboard = null
        link = null
    }

    private fun lose(now: Duration) {
        forgetLine()
        // A connection that ends before the welcome never had the client in the room: it is a login that failed.
        val wasInRoom = phase !is Phase.AwaitingWelcome
        if (wasInRoom) onEvent(ClientEvent.Left(name, LeaveCause.LOST))
        onEvent(ClientEvent.Closed(name))
        val going = rejoin
        if (!wasInRoom && going != null) return rejoinLater(going, "the connection ended before the welcome", now)
        if (going == null) rejoin = Rejoin(resumed = phase.takeIf { it is Phase.Waiting } ?: Phase.Ready)
        phase = Phase.Rejoining(now)
    }

    private fun logIn() {
        phase = Phase.LoggingIn
        rejoin?.let { it.tries++ }
        requestLogin(logins++)
    }

    private fun rejoinLater(rejoin: Rejoin, reason: String, now: Duration) {
        forgetLine()
        if (rejoin.tries < REJOIN_TRIES) {
            phase = Phase.Rejoining(now + REJOIN_PAUSE)
        } else {
            fail(FailureKind.LOST, "lost, and the $REJOIN_TRIES logins after it failed: $reason")
        }
    }

    private fun fail(kind: FailureKind, reason: String) {
        phase = Phase.Failed
        onEvent(ClientEvent.Failed(name, kind, reason))
    }

    private fun finishStep(at: Duration) {
        stepEndedAt = at
        phase = Phase.Ready
    }

    private fun startNextStep(now: Duration): Boolean {
        if (index == script.steps.size) {
            phase = Phase.Finished
            return false
        }
        val step = script.steps[index]
        if (step.isWrite && !pacer.mayWriteAt(now)) {
            phase = Phase.Waiting(pacer.nextWriteAt())
            return true
        }
        if (step == Step.Quit && !mayQuit(now)) {
            phase = Phase.Waiting(now + QUIT_RECHECK)
            return true
        }
        index++
        val keyboard = keyboard
        val link = link
        when (step) {
            is Step.Wait -> phase = Phase.Waiting(stepEndedAt + step.duration)
            is Step.WaitUntil -> phase = Phase.Waiting(maxOf(step.at, stepEndedAt)) // never back before the step before
            Step.Connect -> logIn()
            is Step.Say -> write(now) { checkNotNull(keyboard) { mustConnectFirst(step) }.say(step.text); ClientEvent.Said(name, step.text) }
            Step.Quit -> {
                pacer.wrote(now)
                checkNotNull(keyboard) { mustConnectFirst(step) }.quit()
                onEvent(ClientEvent.Left(name, LeaveCause.QUIT))
                phase = Phase.Closing(now + QUIT_WAIT)
            }
            Step.Vanish -> end(now, LeaveCause.VANISH) { checkNotNull(link) { mustConnectFirst(step) }.vanish() }
            Step.Reset -> end(now, LeaveCause.RESET) { checkNotNull(link) { mustConnectFirst(step) }.reset() }
        }
        return true
    }

    // A script that types or ends a line before it has one is written wrong.
    private fun mustConnectFirst(step: Step) = "$name has no connection for $step: a script connects first"

    private fun write(now: Duration, send: () -> ClientEvent) {
        val event = send()
        pacer.wrote(now)
        onEvent(event)
        finishStep(now)
    }

    private fun end(now: Duration, cause: LeaveCause, endLine: () -> Unit) {
        endLine()
        forgetLine()
        onEvent(ClientEvent.Left(name, cause))
        onEvent(ClientEvent.Closed(name))
        finishStep(now)
    }

    private fun awaitWelcome(current: Phase.AwaitingWelcome, now: Duration): Boolean {
        if (link?.nick != null) {
            onEvent(ClientEvent.Joined(name))
            val rejoin = rejoin
            if (rejoin == null) {
                finishStep(now)
            } else {
                this.rejoin = null
                phase = rejoin.resumed
            }
            return true
        }
        if (now >= current.deadline) {
            val rejoin = rejoin
            if (rejoin == null) fail(FailureKind.WELCOME, NO_WELCOME) else rejoinLater(rejoin, NO_WELCOME, now)
        }
        return false
    }

    private fun awaitClose(current: Phase.Closing, now: Duration): Boolean {
        if (link?.isConnected == false) {
            forgetLine()
            onEvent(ClientEvent.Closed(name))
            finishStep(now)
            return true
        }
        if (now >= current.deadline) fail(FailureKind.QUIT, "the connection did not close after the quit")
        return false
    }

    private val Step.isWrite: Boolean get() = this is Step.Say || this == Step.Quit
}
