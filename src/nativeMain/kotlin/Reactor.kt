@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import io.github.dandidev.sshc.SelfPipe.wake
import kotlinx.cinterop.*
import kotlinx.coroutines.channels.Channel
import libssh.*
import platform.posix.NI_MAXHOST
import platform.posix.NI_NUMERICHOST
import platform.posix.POLLIN
import platform.posix.getnameinfo
import platform.posix.getpeername
import platform.posix.read
import platform.posix.sockaddr
import platform.posix.sockaddr_storage
import platform.posix.socklen_tVar
import kotlin.time.Clock.System.now
import kotlin.time.TimeSource

// ANSI reset — ends a color run
const val RESET = "\u001b[0m"

// Handshakes count too: an unauthenticated peer holds a socket and a slot just the same.
private const val MAX_CONNECTIONS = 256
private const val MAX_CONNECTIONS_PER_IP = 16

private const val HELP_TEXT =
    "* /nick <name>   change your name\r\n" +
    "* /color <name>  change your color (/color random picks one)\r\n" +
    "* /quit          leave (or Ctrl-C, Ctrl-D)\r\n" +
    "* //text         send text starting with a slash\r\n"

private const val CTRL_C = '\u0003'
private const val CTRL_D = '\u0004'

// name → ANSI color code
val COLORS = mapOf(
    "red"     to "\u001b[31m",
    "green"   to "\u001b[32m",
    "yellow"  to "\u001b[33m",
    "blue"    to "\u001b[34m",
    "magenta" to "\u001b[35m",
    "cyan"    to "\u001b[36m",
    "orange"  to "\u001b[38;5;208m",   // 256-color palette
    "pink"    to "\u001b[38;5;213m",
)

class Reactor {
    private val incoming = Channel<ssh_session>(Channel.UNLIMITED)  // accept → reactor hand-off

    // Called by the accept thread: enqueue the new connection and wake the poll.
    fun submit(session: ssh_session) {
        incoming.trySend(session)
        wake()
    }

    // Runs on the reactor thread, forever.
    fun run() {
        val event = ssh_event_new()

        // self-pipe for waking the poll; Signals pokes the same pipe on shutdown
        ssh_event_add_fd(event, SelfPipe.readFd, POLLIN.toShort(), onWake, null)
        Signals.install()

        val startedAt = TimeSource.Monotonic.markNow()
        val connectLimiter = PerSourceLimiter(CONNECT_BURST, CONNECTS_PER_SECOND)
        val handshaking = mutableListOf<Handshake>()
        val active = mutableListOf<SessionState>()

        // --- event loop ---
        while (!Signals.shutdownRequested) {
            ssh_event_dopoll(event, 500)   // sleeps until socket data, self-pipe wake, or timeout

            if (Signals.shutdownRequested) break

            // (1) pull in newly accepted connections, turning away what's over the limits
            while (true) {
                val session = incoming.tryReceive().getOrNull() ?: break
                val ip = peerIpOf(session)
                val fromIp = handshaking.count { it.peerIp == ip } + active.count { it.peerIp == ip }
                val withinRate = connectLimiter.tryTake(ip, startedAt.elapsedNow()) // every attempt counts
                if (!withinRate || handshaking.size + active.size >= MAX_CONNECTIONS ||
                    fromIp >= MAX_CONNECTIONS_PER_IP) {
                    Log.write("${now()};Reject;$ip")
                    ssh_disconnect(session); ssh_free(session)
                    continue
                }
                val hs = Handshake(session, ip)
                if (hs.advance() == HandshakeStatus.Failed) {
                    hs.close()
                    continue
                }
                // A handshaking session stays out of the event: libssh would poll the shared context
                // from ssh_message_get and blame this session for any other session's socket error.
                // The event only watches the fd, to wake the loop; advance() does the actual reading.
                ssh_event_add_fd(event, hs.fd, POLLIN.toShort(), onHandshakeReadable, null)
                handshaking += hs
            }

            // (2) move every handshake on as far as its client's data allows
            val pending = handshaking.iterator()
            while (pending.hasNext()) {
                val hs = pending.next()
                val status = if (hs.expired) {
                    Log.write("${now()};Timeout;${hs.peerIp}")
                    HandshakeStatus.Failed
                } else hs.advance()
                when (status) {
                    HandshakeStatus.Pending -> {}
                    HandshakeStatus.Failed -> {
                        ssh_event_remove_fd(event, hs.fd)
                        hs.close()
                        pending.remove()
                    }
                    is HandshakeStatus.Ready -> {
                        ssh_event_remove_fd(event, hs.fd)
                        ssh_event_add_session(event, hs.session)
                        active += adopt(status.conn)
                        pending.remove()
                    }
                }
            }

            // (3) drain outbound — reactor thread, so ssh_channel_write is safe
            for (conn in active) {
                // A dropped socket fires no channel callback, so it has to be checked for here.
                if (ssh_is_connected(conn.session) == 0) conn.state = ConnState.CLOSED
                if (conn.state == ConnState.CLOSED) continue
                deliver(conn)
            }

            // (4) clean up closed connections
            val it = active.iterator()
            while (it.hasNext()) {
                val conn = it.next()
                if (conn.state == ConnState.CLOSED) {
                    hubInbox.trySend(HubMsg.Leave(conn))   // hub announces the departure
                    closeConnection(event, conn)
                    it.remove()
                }
            }
        }

        shutdown(event, handshaking, active)   // reactor closes itself before returning
    }
}

// A finished handshake becomes a chat session: wires up its callbacks and greets the user.
private fun adopt(conn: SessionState): SessionState {
    val ref = StableRef.create(conn); conn.ref = ref
    val cb = nativeHeap.alloc<ssh_channel_callbacks_struct>()  // must outlive the channel
    cb.size = sizeOf<ssh_channel_callbacks_struct>().convert() // ssh_callbacks_init is a macro
    cb.userdata = ref.asCPointer()
    cb.channel_data_function = onData
    cb.channel_eof_function = onEof
    cb.channel_close_function = onClose
    conn.cbPtr = cb.ptr
    ssh_set_channel_callbacks(conn.channel, cb.ptr)
    conn.state = ConnState.READY
    writePrompt(conn)
    hubInbox.trySend(HubMsg.Join(conn))   // hub settles the final nick and sends the welcome
    return conn
}

// Numeric address of the connected peer; limits count "unknown" peers as one source.
private fun peerIpOf(session: ssh_session): String = memScoped {
    val addr = alloc<sockaddr_storage>()
    val addrLen = alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_storage>().convert() }
    val host = allocArray<ByteVar>(NI_MAXHOST)
    val sa = addr.ptr.reinterpret<sockaddr>()
    if (getpeername(ssh_get_fd(session), sa, addrLen.ptr) != 0 ||
        getnameinfo(sa, addrLen.value, host, NI_MAXHOST.convert(), null, 0u, NI_NUMERICHOST) != 0) {
        return@memScoped "unknown"
    }
    host.toKString()
}

// Acts on one finished input line. Replies that concern only the sender skip the hub and the limit.
private fun handleLine(st: SessionState, line: String) {
    when (val input = parseLine(line)) {
        Input.Quit -> {
            quit(st)
            return
        }
        Input.Help -> channelWrite(st.channel, HELP_TEXT)
        is Input.Usage -> channelWrite(st.channel, "* usage: ${input.text}\r\n")
        is Input.Unknown -> channelWrite(st.channel, "* unknown command ${input.command}, try /help\r\n")
        is Input.Say -> sendToHub(st, HubMsg.Say(st, input.text))
        is Input.Nick -> sendToHub(st, HubMsg.Nick(st, input.name))
        is Input.Color -> sendToHub(st, HubMsg.Color(st, input.name))
    }
    writePrompt(st)
}

private fun sendToHub(st: SessionState, msg: HubMsg) {
    if (st.tryTakeMessageToken()) hubInbox.trySend(msg)
    else channelWrite(st.channel, "* too many messages, this one was not sent\r\n")
}

// Drains all pending outbound lines for one session and prints them "above"
// the user's current input, redrawing prompt + buffer once at the end.
private fun deliver(st: SessionState) {
    val sb = StringBuilder()
    while (true) {
        val line = st.outbound.tryReceive().getOrNull() ?: break
        sb.append(line).append("\r\n")
    }
    if (sb.isEmpty()) return // nothing pending → don't touch the screen

    val out = "\r\u001b[K" + // clear the current input line, once
            sb.toString() + // all pending messages, stacked
            "${st.colored()}: " + st.lineBuf.toString() // redraw prompt + buffer, once
    channelWrite(st.channel, out)
}

fun SessionState.colored(): String = "$color$nick$RESET"

// Writes the prompt for a fresh input line. Reactor thread only.
private fun writePrompt(st: SessionState) {
    channelWrite(st.channel, "${st.colored()}: ")
}

// The user asked to leave: ssh exits with status 0, and the reactor cleans up after the poll.
private fun quit(st: SessionState) {
    ssh_channel_request_send_exit_status(st.channel, 0)
    st.state = ConnState.CLOSED
}

// Raw write to a channel, no line ending appended. Reactor thread only.
private fun channelWrite(channel: ssh_channel?, s: String) {
    val bytes = s.encodeToByteArray()
    bytes.usePinned { ssh_channel_write(channel, it.addressOf(0), bytes.size.convert()) }
}

// Handshake socket has data: returning from the poll is all that's needed, advance() reads it.
val onHandshakeReadable = staticCFunction { _: Int, _: Int, _: COpaquePointer? -> 0 }

// wake-fd drain callback — top-level, since staticCFunction can't capture.
val onWake = staticCFunction { fd: Int, _: Int, _: COpaquePointer? ->
    memScoped { val buf = allocArray<ByteVar>(64); while (read(fd, buf, 64u) > 0) {} }
    0
}

// Incoming data: split into lines, hand each line to the hub.
val onData = staticCFunction {
        _: ssh_session?, channel: ssh_channel?, data: COpaquePointer?, len: UInt,
        _: Int, userdata: COpaquePointer? ->
    val st = userdata!!.asStableRef<SessionState>().get()
    val chunk = data!!.reinterpret<ByteVar>().readBytes(len.toInt()).decodeToString()
    for (ch in chunk) {
        if (st.state == ConnState.CLOSED) break // quit earlier in this chunk: ignore the rest
        if (!st.escapes.accept(ch)) continue
        when {
            // Enter: finish the line → hub, and move the cursor to a fresh line
            ch == '\r' || ch == '\n' -> {
                channelWrite(channel, "\r\n")
                val line = st.lineBuf.toString().trim(); st.lineBuf.clear()
                if (line.isEmpty()) writePrompt(st) else handleLine(st, line)
            }
            // Ctrl-C / Ctrl-D: the client's raw-mode pty sends these as plain bytes
            ch == CTRL_C || ch == CTRL_D -> {
                channelWrite(channel, "\r\n") // leave the user's shell prompt on a fresh line
                quit(st)
            }
            // Backspace / delete: drop last char from buffer AND erase it on screen
            ch == '\u007f' || ch == '\b' -> {
                if (st.lineBuf.isNotEmpty()) {
                    st.lineBuf.deleteAt(st.lineBuf.length - 1)
                    channelWrite(channel, "\b \b")
                }
            }
            // Printable: keep it AND echo it back so the user sees what they type.
            // A full line drops further input, so a client can't grow the buffer without bound.
            isDisplayable(ch) -> {
                if (st.lineBuf.length < MAX_LINE_LENGTH) {
                    st.lineBuf.append(ch)
                    channelWrite(channel, ch.toString())
                }
            }
            // Everything else (tab, other ctrl keys) → discard
        }
    }
    len.toInt()
}

// Client sent EOF: just mark it — the reactor cleans up after the poll.
val onEof = staticCFunction {
        _: ssh_session?, _: ssh_channel?, userdata: COpaquePointer? ->
    val st = userdata!!.asStableRef<SessionState>().get()
    st.state = ConnState.CLOSED
    Unit   // eof callback returns void
}

// Channel closed (covers abrupt disconnects EOF may miss).
val onClose = staticCFunction {
        _: ssh_session?, _: ssh_channel?, userdata: COpaquePointer? ->
    val st = userdata!!.asStableRef<SessionState>().get()
    st.state = ConnState.CLOSED
    Unit
}

// Releases everything a session owns. Reactor thread only.
private fun closeConnection(event: ssh_event?, conn: SessionState) {
    ssh_event_remove_session(event, conn.session)
    ssh_channel_close(conn.channel); ssh_channel_free(conn.channel)
    ssh_disconnect(conn.session); ssh_free(conn.session)
    conn.cbPtr?.let { nativeHeap.free(it) }
    conn.ref?.dispose()
    conn.outbound.close()
}

private fun shutdown(event: ssh_event?, handshaking: MutableList<Handshake>, active: MutableList<SessionState>) {
    for (hs in handshaking) {
        ssh_event_remove_fd(event, hs.fd)
        hs.close()
    }
    handshaking.clear()
    for (conn in active) {
        channelWrite(conn.channel, "\r\n* server shutting down\r\n")
        closeConnection(event, conn)
    }
    active.clear()
    SelfPipe.close()        // reactor owned the read end in its poll; close the pipe
    Log.write("Reactor stopped.")
}