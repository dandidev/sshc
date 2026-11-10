@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.SshChannel
import io.github.dandidev.sshc.ssh.SshChannelEvents
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.convert
import kotlinx.cinterop.free
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.usePinned
import libssh.ssh_channel
import libssh.ssh_channel_callbacks_struct
import libssh.ssh_channel_close
import libssh.ssh_channel_free
import libssh.ssh_channel_is_eof
import libssh.ssh_channel_read_nonblocking
import libssh.ssh_channel_request_send_exit_status
import libssh.ssh_channel_send_eof
import libssh.ssh_channel_write
import libssh.ssh_session
import libssh.ssh_set_channel_callbacks

private const val READ_BUFFER_BYTES = 4096

/**
 * The libssh channel of one client, and the only owner of its `ssh_channel` and of what its callbacks need.
 *
 * It turns libssh's C callbacks into calls on [SshChannelEvents], and the C return values into plain results.
 * Its [LibSshSession] frees it, so that the session and its channel go in the right order. Reactor thread only.
 */
internal class LibSshChannel(private val handle: ssh_channel) : SshChannel {
    private var events: StableRef<SshChannelEvents>? = null
    private var callbacks: ssh_channel_callbacks_struct? = null // must outlive the channel

    override val hasInputEnded: Boolean get() = ssh_channel_is_eof(handle) != 0

    override fun listen(events: SshChannelEvents) {
        val ref = StableRef.create(events)
        val callbacks = nativeHeap.alloc<ssh_channel_callbacks_struct>()
        callbacks.size = sizeOf<ssh_channel_callbacks_struct>().convert() // ssh_callbacks_init is a macro
        callbacks.userdata = ref.asCPointer()
        callbacks.channel_data_function = onData
        callbacks.channel_eof_function = onEof
        callbacks.channel_close_function = onClose
        ssh_set_channel_callbacks(handle, callbacks.ptr)
        this.events = ref
        this.callbacks = callbacks
    }

    override fun readWaitingOrNull(): ByteArray? {
        val buffer = ByteArray(READ_BUFFER_BYTES)
        val count = buffer.usePinned { ssh_channel_read_nonblocking(handle, it.addressOf(0), buffer.size.convert(), 0) }
        return if (count > 0) buffer.copyOf(count) else null
    }

    // ssh_channel_write runs libssh's poll, which can call the listener back while this is still running.
    override fun sendSomeOrNull(bytes: ByteArray): Int? {
        val written = bytes.usePinned { ssh_channel_write(handle, it.addressOf(0), bytes.size.convert()) }
        return if (written < 0) null else written
    }

    override fun sendExitStatus(status: Int) {
        ssh_channel_request_send_exit_status(handle, status)
    }

    override fun sendEof() {
        ssh_channel_send_eof(handle)
    }

    override fun sendClose() {
        ssh_channel_close(handle)
    }

    /** Frees the channel, then what its callbacks needed. Only its session calls this. */
    fun close() {
        ssh_channel_close(handle)
        ssh_channel_free(handle)
        callbacks?.let { nativeHeap.free(it) }
        events?.dispose()
    }
}

private fun eventsOf(userdata: COpaquePointer?): SshChannelEvents = userdata!!.asStableRef<SshChannelEvents>().get()

private val onData = staticCFunction {
        _: ssh_session?, _: ssh_channel?, data: COpaquePointer?, len: UInt,
        _: Int, userdata: COpaquePointer? ->
    eventsOf(userdata).store(data!!.reinterpret<ByteVar>().readBytes(len.toInt()))
    len.toInt()
}

// Client sent EOF: it still has to read our exit status, so this ends the connection the way a quit does.
private val onEof = staticCFunction { _: ssh_session?, _: ssh_channel?, userdata: COpaquePointer? ->
    eventsOf(userdata).handleInputEnd()
}

// Channel closed (covers abrupt disconnects EOF may miss).
private val onClose = staticCFunction { _: ssh_session?, _: ssh_channel?, userdata: COpaquePointer? ->
    eventsOf(userdata).handleChannelEnd()
}
