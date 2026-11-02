@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import io.github.dandidev.sshc.SelfPipe.wake
import kotlinx.cinterop.*
import kotlinx.coroutines.channels.Channel
import libssh.*
import platform.posix.POLLIN
import platform.posix.read

// ANSI reset — ends a color run
const val RESET = "\u001b[0m"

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
    private val incoming = Channel<SessionState>(Channel.UNLIMITED)  // accept → reactor hand-off

    // Called by the accept thread: enqueue the ready connection and wake the poll.
    fun submit(conn: SessionState) {
        incoming.trySend(conn)
        wake()
    }

    // Runs on the reactor thread, forever.
    fun run() {
        val event = ssh_event_new()

        // self-pipe for waking the poll; Signals pokes the same pipe on shutdown
        ssh_event_add_fd(event, SelfPipe.readFd, POLLIN.toShort(), onWake, null)
        Signals.install()

        val active = mutableListOf<SessionState>()

        // --- event loop ---
        while (!Signals.shutdownRequested) {
            ssh_event_dopoll(event, 500)   // sleeps until socket data, self-pipe wake, or timeout

            if (Signals.shutdownRequested) break

            // (1) pull in newly handed-off sessions
            while (true) {
                val conn = incoming.tryReceive().getOrNull() ?: break
                val ref = StableRef.create(conn); conn.ref = ref
                val cb = nativeHeap.alloc<ssh_channel_callbacks_struct>()  // must outlive the channel
                cb.size = sizeOf<ssh_channel_callbacks_struct>().convert() // ssh_callbacks_init is a macro
                cb.userdata = ref.asCPointer()
                cb.channel_data_function = onData
                cb.channel_eof_function = onEof
                cb.channel_close_function = onClose
                conn.cbPtr = cb.ptr
                ssh_set_channel_callbacks(conn.channel, cb.ptr)
                ssh_event_add_session(event, conn.session)
                active += conn
                conn.state = ConnState.READY
                channelWrite(conn.channel, "Welcome, ${conn.nick}!\r\n")
                writePrompt(conn)                     // Welcome then prompt, same direct path → order guaranteed
                hubInbox.trySend(HubMsg.Join(conn))   // hub only announces to the others
            }

            // (2) drain outbound — reactor thread, so ssh_channel_write is safe
            for (conn in active) {
                // A dropped socket fires no channel callback, so it has to be checked for here.
                if (ssh_is_connected(conn.session) == 0) conn.state = ConnState.CLOSED
                if (conn.state == ConnState.CLOSED) continue
                deliver(conn)
            }

            // (3) clean up closed connections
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

        shutdown(event, active)   // reactor closes itself before returning
    }
}

fun parseLine(from: SessionState, line: String): HubMsg = when {
    line.startsWith("/nick ")  -> HubMsg.Nick(from, line.removePrefix("/nick ").trim())
    line.startsWith("/color ") -> HubMsg.Color(from, line.removePrefix("/color ").trim())
    else -> HubMsg.Say(from, line)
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
        when {
            // Enter: finish the line → hub, and move the cursor to a fresh line
            ch == '\r' || ch == '\n' -> {
                channelWrite(channel, "\r\n")
                val line = st.lineBuf.toString().trim(); st.lineBuf.clear()
                if (line == "/quit") quit(st)
                else {
                    if (line.isNotEmpty()) hubInbox.trySend(parseLine(st, line))   // was: HubMsg.Say(st, line)
                    writePrompt(st)
                }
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
            // Everything else (arrows, tab, ctrl keys, escape sequences) → discard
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

private fun shutdown(event: ssh_event?, active: MutableList<SessionState>) {
    for (conn in active) {
        channelWrite(conn.channel, "\r\n* server shutting down\r\n")
        closeConnection(event, conn)
    }
    active.clear()
    SelfPipe.close()        // reactor owned the read end in its poll; close the pipe
    println("Reactor stopped.")
}