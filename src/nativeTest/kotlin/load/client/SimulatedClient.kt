package io.github.dandidev.sshc.load.client

import io.github.dandidev.sshc.load.script.ClientScript
import io.github.dandidev.sshc.load.script.Destination
import io.github.dandidev.sshc.load.script.Step
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** How long a client gets to see its welcome after its login; the server's login timeout is shorter. */
internal val WELCOME_WAIT = 10.seconds

/** How long a client that has quit gets to see the connection close: the server closes it after its QUIT_GRACE of 2 s. */
internal val QUIT_WAIT = 3.seconds

// How often a client that is held back from quitting asks again.
private val QUIT_RECHECK = 100.milliseconds

private sealed interface Phase {
    data object Ready : Phase
    data class Waiting(val until: Duration) : Phase
    data object LoggingIn : Phase
    data class AwaitingWelcome(val deadline: Duration) : Phase
    data class Closing(val deadline: Duration) : Phase
    data object Finished : Phase
    data object Failed : Phase
}

/**
 * One client playing its [script]: it goes through the steps as time passes, over the keyboard and the link the run gives
 * it once the login is done, and tells [onEvent] what it did, so that nothing else has to watch it. It never waits and
 * never closes a link; the run does. A write waits for the [pacer]. A wait counts from the end of the step
 * before, which for a wait is the time it was due, so a late call keeps the script's schedule and the waits that
 * follow pass at once. Chat thread only.
 *
 * @param requestLogin asks the run to log this client in; the answer comes as [loggedIn] or [loginFailed].
 * @param mayQuit says whether the client may quit at a time: the run holds the quits at the end until what was said
 * has arrived.
 */
internal class SimulatedClient(
    private val script: ClientScript,
    private val pacer: WritePacer,
    private val requestLogin: () -> Unit,
    private val onEvent: (ClientEvent) -> Unit,
    private val mayQuit: (Duration) -> Boolean = { true },
) {
    private val name = script.name
    private var index = 0
    private var stepEndedAt = Duration.ZERO
    private var phase: Phase = Phase.Ready
    private var keyboard: Keyboard? = null
    private var link: Link? = null

    /** Whether the client has done all its steps or cannot go on. */
    val isDone: Boolean get() = phase == Phase.Finished || phase == Phase.Failed

    /** Tells the client that its login is done and [keyboard] and [link] are its own, at [now]. */
    fun loggedIn(keyboard: Keyboard, link: Link, now: Duration) {
        this.keyboard = keyboard
        this.link = link
        phase = Phase.AwaitingWelcome(now + WELCOME_WAIT)
    }

    /** Tells the client that its login failed, for [reason]. */
    fun loginFailed(reason: String) = fail(FailureKind.LOGIN, reason)

    /** Does what is due at [now]: as many steps as can be done without waiting. */
    fun advance(now: Duration) {
        while (true) {
            if (isLost()) return lose()
            val moved = when (val current = phase) {
                Phase.Ready -> startNextStep(now)
                is Phase.Waiting -> (now >= current.until).also { if (it) finishStep(current.until) }
                Phase.LoggingIn, Phase.Finished, Phase.Failed -> false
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

    private fun lose() {
        forgetLine()
        onEvent(ClientEvent.Left(name, LeaveCause.LOST))
        onEvent(ClientEvent.Closed(name))
        fail(FailureKind.LOST, "the connection was lost after step $index of ${script.steps.size}: ${script.steps.getOrNull(index - 1)}")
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
            Step.Connect -> {
                phase = Phase.LoggingIn
                requestLogin()
            }
            is Step.Say -> write(now) { keyboard!!.say(step.text); ClientEvent.Said(name, step.text) }
            is Step.SayPrivately -> write(now) { keyboard!!.sayPrivately(step.nick, step.text); ClientEvent.SaidPrivately(name, step.nick, step.text) }
            is Step.GoTo -> write(now) { goTo(keyboard!!, step); ClientEvent.WentTo(name, step.destination) }
            Step.Quit -> {
                pacer.wrote(now)
                keyboard!!.quit()
                onEvent(ClientEvent.Left(name, LeaveCause.QUIT))
                phase = Phase.Closing(now + QUIT_WAIT)
            }
            Step.Vanish -> end(now, LeaveCause.VANISH) { link!!.vanish() }
            Step.Reset -> end(now, LeaveCause.RESET) { link!!.reset() }
        }
        return true
    }

    private fun goTo(keyboard: Keyboard, step: Step.GoTo) = when (val destination = step.destination) {
        Destination.Main -> keyboard.goToMain()
        is Destination.Private -> keyboard.goToPrivate(destination.nick)
    }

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
            finishStep(now)
            return true
        }
        if (now >= current.deadline) fail(FailureKind.WELCOME, "no welcome after the login")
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

    private val Step.isWrite: Boolean get() = this is Step.Say || this is Step.SayPrivately || this is Step.GoTo || this == Step.Quit
}
