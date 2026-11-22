@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.free
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.staticCFunction
import libssh.ssh_channel
import libssh.ssh_channel_callbacks_struct
import libssh.ssh_session
import libssh.ssh_set_channel_callbacks

// What the callbacks saw, in order: "data:<text>", "eof", "close" and "window:<bytes>".
private val seen = mutableListOf<String>()

private val recordData = staticCFunction {
        _: ssh_session?, _: ssh_channel?, data: COpaquePointer?, len: UInt,
        _: Int, _: COpaquePointer? ->
    seen += "data:" + data!!.reinterpret<ByteVar>().readBytes(len.toInt()).decodeToString()
    len.toInt()
}

private val recordEof = staticCFunction { _: ssh_session?, _: ssh_channel?, _: COpaquePointer? -> seen += "eof" }

private val recordClose = staticCFunction { _: ssh_session?, _: ssh_channel?, _: COpaquePointer? -> seen += "close" }

private val recordWindow = staticCFunction { _: ssh_session?, _: ssh_channel?, bytes: UInt, _: COpaquePointer? ->
    seen += "window:$bytes"
    0
}

/**
 * Callbacks for a server channel in a behaviour test, set the way the program sets them (the struct's size filled in
 * by hand, as `ssh_callbacks_init` is a C macro), that write down what libssh calls and when. The data callback takes
 * all the bytes. It owns the callback struct, which must outlive the channel. Test thread only.
 */
internal class ChannelCallbackRecorder {
    private val callbacks = nativeHeap.alloc<ssh_channel_callbacks_struct>()

    /** What the callbacks have seen so far, in order: `data:<text>`, `eof`, `close` and `window:<bytes>`. */
    val events: List<String> get() = seen

    init {
        seen.clear()
        callbacks.channel_data_function = recordData
        callbacks.channel_eof_function = recordEof
        callbacks.channel_close_function = recordClose
        callbacks.channel_write_wontblock_function = recordWindow
    }

    /** Sets the callbacks on [channel] with the struct's size filled in unless [size] says otherwise, and returns what `ssh_set_channel_callbacks` returns. */
    fun install(channel: ssh_channel, size: Int = sizeOf<ssh_channel_callbacks_struct>().toInt()): Int {
        callbacks.size = size.convert()
        return ssh_set_channel_callbacks(channel, callbacks.ptr)
    }

    /** Frees the callback struct. */
    fun close() = nativeHeap.free(callbacks)
}

/** Polls [room] until the recorder has seen [event] or a number of polls has passed; returns whether it has. */
internal fun ChannelCallbackRecorder.pollUntilSeen(room: LoggedInRoom, event: String): Boolean {
    repeat(POLL_ROUNDS) {
        if (event in events) return true
        room.poll(timeoutMs = POLL_MS)
    }
    return event in events
}

private const val POLL_ROUNDS = 20
private const val POLL_MS = 50

/** Runs [test] with a [ChannelCallbackRecorder], and closes it after. */
internal inline fun withRecorder(test: (ChannelCallbackRecorder) -> Unit) {
    val recorder = ChannelCallbackRecorder()
    try {
        test(recorder)
    } finally {
        recorder.close()
    }
}
