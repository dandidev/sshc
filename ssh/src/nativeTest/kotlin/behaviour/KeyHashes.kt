@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.get
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import libssh.SSH_KEYTYPE_ED25519
import libssh.SSH_OK
import libssh.ssh_key
import libssh.ssh_keyVar
import libssh.ssh_pki_generate_key
import libssh.ssh_publickey_hash_type
import libssh.ssh_get_publickey_hash
import platform.posix.size_tVar

/** Makes a fresh ed25519 key for a test, which the caller frees with `ssh_key_free`. */
internal fun newKey(): ssh_key = memScoped {
    val generated = alloc<ssh_keyVar>()
    check(ssh_pki_generate_key(SSH_KEYTYPE_ED25519, null, generated.ptr) == SSH_OK) { "key generation failed" }
    checkNotNull(generated.value)
}

/** Returns the SHA256 hash of [key] as `ssh_get_publickey_hash` gives it, copied to a list of bytes. */
internal fun sha256Of(key: ssh_key): List<Int> = memScoped {
    val hash = alloc<CPointerVar<UByteVar>>()
    val length = alloc<size_tVar>()
    check(ssh_get_publickey_hash(key, ssh_publickey_hash_type.SSH_PUBLICKEY_HASH_SHA256, hash.ptr, length.ptr) == SSH_OK) { "hashing failed" }
    val bytes = List(length.value.toInt()) { hash.value!![it].toInt() }
    libssh.ssh_clean_pubkey_hash(hash.ptr)
    bytes
}

/** Returns the SHA256 fingerprint of [key] in the text form the program uses, such as `SHA256:...`, made with libssh's own two functions. */
internal fun fingerprintOf(key: ssh_key): String = memScoped {
    val hash = alloc<CPointerVar<UByteVar>>()
    val length = alloc<size_tVar>()
    check(ssh_get_publickey_hash(key, ssh_publickey_hash_type.SSH_PUBLICKEY_HASH_SHA256, hash.ptr, length.ptr) == SSH_OK) { "hashing failed" }
    val fingerprint = checkNotNull(libssh.ssh_get_fingerprint_hash(ssh_publickey_hash_type.SSH_PUBLICKEY_HASH_SHA256, hash.value, length.value))
    val text = fingerprint.toKString()
    libssh.ssh_string_free_char(fingerprint)
    libssh.ssh_clean_pubkey_hash(hash.ptr)
    text
}
