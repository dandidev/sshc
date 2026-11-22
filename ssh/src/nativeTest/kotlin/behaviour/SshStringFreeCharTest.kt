@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import libssh.ssh_get_fingerprint_hash
import libssh.ssh_publickey_hash_type
import libssh.ssh_string_free_char
import kotlin.test.Test
import kotlin.test.assertEquals

/** What `ssh_string_free_char` does, measured with libssh 0.12.2: it frees the fingerprint text, and takes the null that a failed fingerprint gives. */
class SshStringFreeCharTest {
    @Test
    fun `frees a fingerprint that was copied before`() = memScoped {
        val hash = allocArray<UByteVar>(HASH_BYTES)
        val fingerprint = ssh_get_fingerprint_hash(ssh_publickey_hash_type.SSH_PUBLICKEY_HASH_SHA256, hash, HASH_BYTES.convert())
        val copy = fingerprint?.toKString()
        ssh_string_free_char(fingerprint)
        assertEquals("SHA256:".length + FINGERPRINT_BASE64_CHARS, copy?.length)
    }

    @Test
    fun `takes null`() {
        ssh_string_free_char(null)
    }

    private companion object {
        const val HASH_BYTES = 32
        const val FINGERPRINT_BASE64_CHARS = 43
    }
}
