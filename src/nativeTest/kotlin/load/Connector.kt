@file:OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class, ExperimentalAtomicApi::class)

package io.github.dandidev.sshc.load

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** What came of one login. */
internal sealed interface LoginOutcome<out C> {
    /** The client [client] is logged in, for its [login]th time from 0, over [connection]. */
    data class Joined<C>(val client: String, val connection: C, val login: Int = 0) : LoginOutcome<C>

    /** The login of [client] failed, for [reason]. */
    data class Failed(val client: String, val reason: String) : LoginOutcome<Nothing>
}

/**
 * Logs clients in on a thread of its own, one after another, because a login blocks: waiting for one on the chat
 * thread would hold up everyone's messages, and that would look like the server's latency. The chat thread asks
 * with [request] and takes what has finished with [takeOutcomes]. Every client has at most one login going, so the
 * two queues are bounded by the number of clients.
 *
 * [connect] logs in the client of the given name from the given source address, for the how-manieth time of that client
 * the login number says, from 0, and returns what the caller needs of it, or throws if the login fails: whatever it throws is a failed login, as a thread that died would leave the client
 * waiting for ever.
 */
internal class Connector<C>(private val connect: (name: String, source: String, login: Int) -> C) {
    private class Request(val name: String, val source: String, val login: Int)

    private val requests = Channel<Request>(Channel.UNLIMITED)
    private val outcomes = Channel<LoginOutcome<C>>(Channel.UNLIMITED)
    private val isStopped = AtomicBoolean(false)
    private val thread = newSingleThreadContext("connector")
    private val serving = CoroutineScope(thread).launch { serve() }

    /** Asks for the login of the client [name] from the address [source], its [login]th, from 0. */
    fun request(name: String, source: String, login: Int = 0) {
        requests.trySend(Request(name, source, login))
    }

    /** Returns every login that has finished since the last call, in the order they finished. */
    fun takeOutcomes(): List<LoginOutcome<C>> {
        val taken = mutableListOf<LoginOutcome<C>>()
        while (true) taken += outcomes.tryReceive().getOrNull() ?: return taken
    }

    /** Stops starting logins: the one going on finishes, and those not started are dropped. */
    fun stop() {
        isStopped.store(true)
        requests.close()
    }

    /** Stops, and waits for the login that is going on to finish. */
    fun close() {
        stop()
        runBlocking { serving.join() }
        thread.close()
    }

    private suspend fun serve() {
        for (request in requests) {
            if (isStopped.load()) break
            outcomes.trySend(
                try {
                    LoginOutcome.Joined(request.name, connect(request.name, request.source, request.login), request.login)
                } catch (e: Throwable) {
                    LoginOutcome.Failed(request.name, e.message ?: e.toString())
                },
            )
        }
    }
}
