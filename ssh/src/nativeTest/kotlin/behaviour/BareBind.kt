@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import libssh.ssh_bind
import libssh.ssh_bind_free
import libssh.ssh_bind_new
import libssh.ssh_bind_options_e
import libssh.ssh_bind_options_set
import platform.posix.rmdir
import platform.posix.unlink

/**
 * A libssh bind that is made and nothing more, for the tests of the `ssh_bind_*` functions, which each decide what to
 * set and what to call. It owns a directory with a host key and a free loopback port to use, and frees the bind
 * unless a test did. Test thread only.
 */
internal class BareBind {
    private val directory = createTempDirectory()
    private var isFreed = false

    /** The libssh bind. */
    val bind: ssh_bind = ssh_bind_new() ?: error("ssh_bind_new failed")

    /** A host key file that libssh can load. */
    val hostKeyPath = "$directory/hostkey"

    /** A loopback port that was free a moment ago. */
    val port: Int = freePort()

    init {
        writeHostKey(hostKeyPath)
    }

    /** Sets one string option of the bind, and returns what `ssh_bind_options_set` returns. */
    fun set(option: ssh_bind_options_e, value: String): Int = memScoped { ssh_bind_options_set(bind, option, value.cstr.ptr) }

    /** Sets the address, the port and the host key that a listening server needs. */
    fun setAllOptions() {
        set(ssh_bind_options_e.SSH_BIND_OPTIONS_BINDADDR, "127.0.0.1")
        set(ssh_bind_options_e.SSH_BIND_OPTIONS_BINDPORT_STR, port.toString())
        set(ssh_bind_options_e.SSH_BIND_OPTIONS_HOSTKEY, hostKeyPath)
    }

    /** Frees the bind, as a test of `ssh_bind_free` does; calling [close] after it frees nothing twice. */
    fun free() {
        if (isFreed) return
        isFreed = true
        ssh_bind_free(bind)
    }

    /** Frees the bind if it is not freed, and removes the host key and its directory. */
    fun close() {
        free()
        unlink(hostKeyPath)
        rmdir(directory)
    }
}

/** Runs [test] with a [BareBind], and closes it after. */
internal inline fun withBareBind(test: (BareBind) -> Unit) {
    val bind = BareBind()
    try {
        test(bind)
    } finally {
        bind.close()
    }
}
