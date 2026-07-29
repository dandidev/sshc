package io.github.dandidev.sshc

import kotlinx.coroutines.channels.Channel

sealed interface HubMsg {
    data class Join(val s: SessionState) : HubMsg
    data class Leave(val s: SessionState) : HubMsg
    data class Say(val from: SessionState, val text: String) : HubMsg
}

val hubInbox = Channel<HubMsg>(Channel.UNLIMITED)

class Hub(private val reactor: Reactor) {
    private val sessions = mutableSetOf<SessionState>()

    suspend fun run() {
        for (msg in hubInbox) {
            when (msg) {
                is HubMsg.Join -> {
                    sessions += msg.s
                    msg.s.outbound.trySend("Welcome, ${msg.s.nick}! Online: ${sessions.size}.")
                    cast("* ${msg.s.nick} joined", except = msg.s)
                }
                is HubMsg.Leave -> if (sessions.remove(msg.s))
                    cast("* ${msg.s.nick} left")
                is HubMsg.Say -> cast("${msg.from.nick}: ${msg.text}", except = msg.from)
            }
            reactor.wake()
        }
    }

    private fun cast(line: String, except: SessionState? = null) {
        for (s in sessions) if (s !== except) s.outbound.trySend(line)
    }
}