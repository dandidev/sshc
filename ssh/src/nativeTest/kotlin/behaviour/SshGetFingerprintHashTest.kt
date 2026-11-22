@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.set
import kotlinx.cinterop.toKString
import libssh.ssh_get_fingerprint_hash
import libssh.ssh_publickey_hash_type
import libssh.ssh_string_free_char
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

private const val SHA256_BYTES = 32

/**
 * What `ssh_get_fingerprint_hash` gives, measured with libssh 0.12.2: the text `SHA256:` and the hash in base64
 * without padding, which is the fingerprint the log and the user's identity use.
 */
class SshGetFingerprintHashTest {
    @Test
    fun `gives SHA256 then a colon then the base64 of the bytes without padding`() = memScoped {
        val zeros = allocArray<UByteVar>(SHA256_BYTES)
        repeat(SHA256_BYTES) { zeros[it] = 0u }
        val fingerprint = ssh_get_fingerprint_hash(ssh_publickey_hash_type.SSH_PUBLICKEY_HASH_SHA256, zeros, SHA256_BYTES.convert())
        assertEquals("SHA256:" + "A".repeat(SHA256_BASE64_CHARS), fingerprint?.toKString())
        ssh_string_free_char(fingerprint)
    }

    @Test
    fun `gives a different text for different bytes`() = memScoped {
        val zeros = allocArray<UByteVar>(SHA256_BYTES)
        val ones = allocArray<UByteVar>(SHA256_BYTES)
        repeat(SHA256_BYTES) {
            zeros[it] = 0u
            ones[it] = 1u
        }
        val first = ssh_get_fingerprint_hash(ssh_publickey_hash_type.SSH_PUBLICKEY_HASH_SHA256, zeros, SHA256_BYTES.convert())
        val second = ssh_get_fingerprint_hash(ssh_publickey_hash_type.SSH_PUBLICKEY_HASH_SHA256, ones, SHA256_BYTES.convert())
        assertNotEquals(first?.toKString(), second?.toKString())
        ssh_string_free_char(first)
        ssh_string_free_char(second)
    }

    private companion object {
        const val SHA256_BASE64_CHARS = 43 // 32 bytes are 43 characters in base64, the padding left out
    }
}
