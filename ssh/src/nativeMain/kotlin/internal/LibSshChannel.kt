@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.internal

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
 * The libssh [SshChannel], the only owner of one client's `ssh_channel`, turning its C callbacks into
 * [ChannelListener]. Its [LibSshSession] frees it, so they go in the right order. Reactor thread only.
 */
internal class LibSshChannel(private val handle: ssh_channel, private val poller: Poller) : SshChannel {
    private var listener: StableRef<ChannelListener>? = null
    private var callbacks: ssh_channel_callbacks_struct? = null // must outlive the channel

    /** Whether the client has said it won't send anything more. */
    val isEof: Boolean get() = ssh_channel_is_eof(handle) != 0

    /** Reports what happens on the channel to [listener] from now on; call it once. */
    fun setListener(listener: ChannelListener) {
        val ref = StableRef.create(listener)
        val callbacks = nativeHeap.alloc<ssh_channel_callbacks_struct>()
        callbacks.size = sizeOf<ssh_channel_callbacks_struct>().convert() // ssh_callbacks_init is a macro
        callbacks.userdata = ref.asCPointer()
        callbacks.channel_data_function = onData
        callbacks.channel_eof_function = onEof
        callbacks.channel_close_function = onClose
        callbacks.channel_write_wontblock_function = onWindowOpen
        ssh_set_channel_callbacks(handle, callbacks.ptr)
        this.listener = ref
        this.callbacks = callbacks
    }

    /** Reads bytes that didn't go to the listener, such as those sent before [setListener], or returns null. */
    fun readAvailableOrNull(): ByteArray? {
        val buffer = ByteArray(READ_BUFFER_BYTES)
        val count = buffer.usePinned { ssh_channel_read_nonblocking(handle, it.addressOf(0), buffer.size.convert(), 0) }
        return if (count > 0) buffer.copyOf(count) else null
    }

    // ssh_channel_write runs libssh's poll, which can call the listener back while this is still running. If another
    // connection has ended and no poll has read that yet, the write fails the first session written twice, and the
    // client ends as lost with no error, so what is waiting on all the sessions is read first.
    override fun writeSomeOrNull(bytes: ByteArray): Int? {
        poller.waitForEvents(0)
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

    /** Frees the channel, then what its callbacks needed; only its session calls this. */
    fun close() {
        ssh_channel_close(handle)
        ssh_channel_free(handle)
        callbacks?.let { nativeHeap.free(it) }
        listener?.dispose()
    }
}

private fun listenerOf(userdata: COpaquePointer?): ChannelListener = userdata!!.asStableRef<ChannelListener>().get()

private val onData = staticCFunction {
        _: ssh_session?, _: ssh_channel?, data: COpaquePointer?, len: UInt,
        _: Int, userdata: COpaquePointer? ->
    listenerOf(userdata).onData(data!!.reinterpret<ByteVar>().readBytes(len.toInt()))
    len.toInt()
}

// Client sent EOF: it still has to read our exit status, so this ends the connection the way a quit does.
private val onEof = staticCFunction { _: ssh_session?, _: ssh_channel?, userdata: COpaquePointer? ->
    listenerOf(userdata).onEof()
}

// Channel closed (covers abrupt disconnects EOF may miss).
private val onClose = staticCFunction { _: ssh_session?, _: ssh_channel?, userdata: COpaquePointer? ->
    listenerOf(userdata).onChannelClose()
}

// The client's window has room again; it also comes at the start of each channel, with the whole window.
private val onWindowOpen = staticCFunction {
        _: ssh_session?, _: ssh_channel?, _: UInt, userdata: COpaquePointer? ->
    listenerOf(userdata).onWindowOpen()
    0
}
