@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.link.internal

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import libsodium.crypto_generichash
import libsodium.crypto_secretbox_MACBYTES
import libsodium.crypto_secretbox_NONCEBYTES
import libsodium.crypto_secretbox_easy
import libsodium.crypto_secretbox_open_easy
import libsodium.randombytes_buf
import libsodium.sodium_init
import libsodium.sodium_memzero

/** The size of the cluster's key, and of every key made from it. */
internal const val KEY_BYTES = 32

/** The size of the number each end of a connection draws. */
internal const val NONCE_BYTES = 24

/** What sealing adds to a packet: its authentication tag. */
internal const val MAC_BYTES = 16

/**
 * The thin adapter over libsodium: random bytes, a key made from a key, and packets sealed and opened with a key and a
 * number that is used once. It speaks in byte arrays; the memory of libsodium never shows.
 */
internal object Cipher {
    init {
        check(sodium_init() >= 0) { "sodium_init failed" }
        check(crypto_secretbox_NONCEBYTES.toInt() == NONCE_BYTES && crypto_secretbox_MACBYTES.toInt() == MAC_BYTES)
    }

    /** Returns [count] bytes from the system's random source. */
    fun randomBytes(count: Int): ByteArray {
        val bytes = ByteArray(count)
        if (count > 0) bytes.usePinned { randombytes_buf(it.addressOf(0), count.convert()) }
        return bytes
    }

    /** Returns the [KEY_BYTES] bytes that [key] and [context] make, always the same for the same two. */
    fun deriveKey(key: ByteArray, context: ByteArray): ByteArray {
        val derived = ByteArray(KEY_BYTES)
        val message = context.copyOf(maxOf(context.size, 1))
        val result = derived.usePinned { out ->
            message.usePinned { input ->
                key.usePinned { keyPinned ->
                    crypto_generichash(
                        out.addressOf(0).reinterpret(), derived.size.convert(),
                        input.addressOf(0).reinterpret(), context.size.convert(),
                        keyPinned.addressOf(0).reinterpret(), key.size.convert(),
                    )
                }
            }
        }
        check(result == 0) { "crypto_generichash failed" }
        return derived
    }

    /** Returns [plain] sealed with [key] under the number [counter], which must not be used again with this key. */
    fun seal(key: ByteArray, counter: Long, plain: ByteArray): ByteArray {
        val message = plain.copyOf(maxOf(plain.size, 1))
        val sealed = ByteArray(plain.size + MAC_BYTES)
        val nonce = nonceOf(counter)
        val result = sealed.usePinned { out ->
            message.usePinned { input ->
                nonce.usePinned { n ->
                    key.usePinned { k ->
                        crypto_secretbox_easy(out.addressOf(0).reinterpret(), input.addressOf(0).reinterpret(), plain.size.convert(), n.addressOf(0).reinterpret(), k.addressOf(0).reinterpret())
                    }
                }
            }
        }
        check(result == 0) { "crypto_secretbox_easy failed" }
        return sealed
    }

    /** Returns what [sealed] holds, or null if it isn't what [seal] made with [key] under [counter]. */
    fun openOrNull(key: ByteArray, counter: Long, sealed: ByteArray): ByteArray? {
        if (sealed.size < MAC_BYTES) return null
        val plain = ByteArray(maxOf(sealed.size - MAC_BYTES, 1))
        val nonce = nonceOf(counter)
        val result = plain.usePinned { out ->
            sealed.usePinned { input ->
                nonce.usePinned { n ->
                    key.usePinned { k ->
                        crypto_secretbox_open_easy(out.addressOf(0).reinterpret(), input.addressOf(0).reinterpret(), sealed.size.convert(), n.addressOf(0).reinterpret(), k.addressOf(0).reinterpret())
                    }
                }
            }
        }
        return if (result == 0) plain.copyOf(sealed.size - MAC_BYTES) else null
    }

    /** Overwrites [bytes] with zeros, so that a key doesn't stay in memory. */
    fun wipe(bytes: ByteArray) {
        if (bytes.isNotEmpty()) bytes.usePinned { sodium_memzero(it.addressOf(0), bytes.size.convert()) }
    }

    // The number that is used once: the counter in the first eight bytes, the rest zeros.
    private fun nonceOf(counter: Long) = ByteArray(NONCE_BYTES) { i -> if (i < Long.SIZE_BYTES) (counter shr (i * 8)).toByte() else 0 }
}
