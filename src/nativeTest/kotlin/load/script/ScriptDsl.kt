package io.github.dandidev.sshc.load.script

import kotlin.time.Duration

@DslMarker
internal annotation class ScriptDsl

/** Builds the script of one client; see [client]. */
@ScriptDsl
internal class ScriptBuilder {
    private val steps = mutableListOf<Step>()

    /** Waits for [duration] after the step before. */
    fun wait(duration: Duration) {
        steps += Step.Wait(duration)
    }

    /** Waits until [at] after the start of the run. */
    fun waitUntil(at: Duration) {
        steps += Step.WaitUntil(at)
    }

    /** Opens a connection and logs in. */
    fun connect() {
        steps += Step.Connect
    }

    /** Says [text] in the room the client is in. */
    fun say(text: String) {
        steps += Step.Say(text)
    }

    /** Says [text] to the user whose nick is [nick]. */
    fun sayPrivately(nick: String, text: String) {
        steps += Step.SayPrivately(nick, text)
    }

    /** Goes to the main room. */
    fun goToMain() {
        steps += Step.GoTo(Destination.Main)
    }

    /** Goes to the private room with the user whose nick is [nick]. */
    fun goToPrivate(nick: String) {
        steps += Step.GoTo(Destination.Private(nick))
    }

    /** Asks to leave. */
    fun quit() {
        steps += Step.Quit
    }

    /** Ends the connection without any goodbye. */
    fun vanish() {
        steps += Step.Vanish
    }

    /** Ends the connection with a reset. */
    fun reset() {
        steps += Step.Reset
    }

    /** Writes the steps of [block] out [times] times. */
    fun repeat(times: Int, block: ScriptBuilder.() -> Unit) {
        require(times >= 0) { "repeat needs a count of zero or more, got $times" }
        for (index in 0..<times) block()
    }

    internal fun build(name: String): ClientScript = ClientScript(name, steps.toList())
}

/** Builds a scenario out of its clients; see [scenario]. */
@ScriptDsl
internal class ScenarioBuilder {
    private val scripts = mutableListOf<ClientScript>()

    /** Adds the client [name], whose steps [block] writes. */
    fun client(name: String, block: ScriptBuilder.() -> Unit) {
        scripts += ScriptBuilder().apply(block).build(name)
    }

    internal fun build(name: String): Scenario = Scenario(name, scripts.toList())
}

/** Returns the script of the client [name], as [block] writes it. */
internal fun client(name: String, block: ScriptBuilder.() -> Unit): ClientScript = ScriptBuilder().apply(block).build(name)

/** Returns the scenario [name] with the clients [block] adds. */
internal fun scenario(name: String, block: ScenarioBuilder.() -> Unit): Scenario = ScenarioBuilder().apply(block).build(name)
