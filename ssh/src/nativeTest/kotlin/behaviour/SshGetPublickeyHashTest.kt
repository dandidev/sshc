@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import libssh.SSH_OK
import libssh.ssh_clean_pubkey_hash
import libssh.ssh_get_publickey_hash
import libssh.ssh_key_free
import libssh.ssh_message_free
import libssh.ssh_message_auth_pubkey
import libssh.ssh_publickey_hash_type
import platform.posix.size_tVar
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

private const val SHA256_BYTES = 32

/** What `ssh_get_publickey_hash` gives, measured with libssh 0.12.2: the 32 bytes that identify a key, the same for the same key. */
class SshGetPublickeyHashTest {
    @Test
    fun `returns SSH_OK and 32 bytes for the SHA256 hash of a key`() {
        val key = newKey()
        try {
            memScoped {
                val hash = alloc<CPointerVar<UByteVar>>()
                val length = alloc<size_tVar>()
                assertEquals(SSH_OK, ssh_get_publickey_hash(key, ssh_publickey_hash_type.SSH_PUBLICKEY_HASH_SHA256, hash.ptr, length.ptr))
                assertEquals(SHA256_BYTES, length.value.toInt())
                ssh_clean_pubkey_hash(hash.ptr)
            }
        } finally {
            ssh_key_free(key)
        }
    }

    @Test
    fun `gives the same bytes for the same key and other bytes for another key`() {
        val key = newKey()
        val other = newKey()
        try {
            assertEquals(sha256Of(key), sha256Of(key))
            assertNotEquals(sha256Of(key), sha256Of(other))
        } finally {
            ssh_key_free(key)
            ssh_key_free(other)
        }
    }

    @Test
    fun `gives for the key libssh read from a login the bytes of the client's own key`() = withManualLogin { login ->
        val request = login.firstAuthRequest()
        val offered = checkNotNull(ssh_message_auth_pubkey(request))
        assertEquals(sha256Of(login.client.publicKey), sha256Of(offered))
        ssh_message_free(request)
    }
}
