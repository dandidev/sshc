package io.github.dandidev.sshc

import kotlinx.coroutines.channels.Channel

sealed interface HubMsg {
    data class Join(val s: SessionState) : HubMsg
    data class Leave(val s: SessionState) : HubMsg
    data class Say(val from: SessionState, val text: String) : HubMsg
    data class Nick(val s: SessionState, val newNick: String) : HubMsg
    data class Color(val s: SessionState, val name: String) : HubMsg
}

val hubInbox = Channel<HubMsg>(Channel.UNLIMITED)

class Hub(private val reactor: Reactor) {
    private val sessions = mutableSetOf<SessionState>()

    suspend fun run() {
        for (msg in hubInbox) {
            when (msg) {
                is HubMsg.Join -> {
                    sessions += msg.s
                    cast("* ${msg.s.colored()} joined", except = msg.s)
                }
                is HubMsg.Leave -> if (sessions.remove(msg.s))
                    cast("* ${msg.s.colored()} left")
                is HubMsg.Say -> cast("${msg.from.colored()}: ${msg.text}", except = msg.from)
                is HubMsg.Nick -> {
                    val clean = cleanNick(msg.s, msg.newNick)
                    when {
                        clean == msg.s.nick -> {} // no change
                        sessions.any { it !== msg.s && it.nick.equals(clean, ignoreCase = true) }
                            -> msg.s.outbound.trySend("* name '$clean' is taken")
                        else -> {
                            val old = msg.s.nick
                            msg.s.nick = clean
                            cast("* $old (${msg.s.shortId()}) is now ${msg.s.colored()}") // id shows same person
                        }
                    }
                }
                is HubMsg.Color -> {
                    val code = if (msg.name.equals("random", true)) COLORS.values.random()
                    else COLORS[msg.name.lowercase()]
                    if (code == null)
                        msg.s.outbound.trySend("* unknown color — try: ${COLORS.keys.joinToString(", ")}")
                    else {
                        msg.s.color = code
                        msg.s.outbound.trySend("* color set to ${msg.name}")
                    }
                }
            }
            SelfPipe.wake()
        }
    }

    private fun cast(line: String, except: SessionState? = null) {
        for (s in sessions) if (s !== except) s.outbound.trySend(line)
    }

    fun cleanNick(s: SessionState, raw: String): String =
        raw.filter { it.code >= 0x20 && it.code != 0x7f }.trim().take(24)
            .ifEmpty { "guest-${s.id.take(6)}" }

    fun SessionState.shortId(): String =
        id.substringAfter("SHA256:").take(8)
}