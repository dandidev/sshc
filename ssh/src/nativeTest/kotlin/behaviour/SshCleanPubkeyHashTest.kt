@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import libssh.ssh_clean_pubkey_hash
import libssh.ssh_get_publickey_hash
import libssh.ssh_key_free
import libssh.ssh_publickey_hash_type
import platform.posix.size_tVar
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** What `ssh_clean_pubkey_hash` does, measured with libssh 0.12.2: it frees the hash that `ssh_get_publickey_hash` allocated and clears the pointer. */
class SshCleanPubkeyHashTest {
    @Test
    fun `frees the hash and sets the pointer to null`() {
        val key = newKey()
        try {
            memScoped {
                val hash = alloc<CPointerVar<UByteVar>>()
                val length = alloc<size_tVar>()
                ssh_get_publickey_hash(key, ssh_publickey_hash_type.SSH_PUBLICKEY_HASH_SHA256, hash.ptr, length.ptr)
                assertNotNull(hash.value)
                ssh_clean_pubkey_hash(hash.ptr)
                assertNull(hash.value)
            }
        } finally {
            ssh_key_free(key)
        }
    }
}
