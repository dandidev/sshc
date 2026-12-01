package io.github.dandidev.sshc.ssh.internal

// What libssh writes before the hash of a key: the algorithm and a colon.
private const val KEY_FINGERPRINT_PREFIX = "SHA256:"

// How much of the hash tells two keys apart next to a name.
private const val SHORT_LENGTH = 8

/** Returns the part of [fingerprint] that is short enough to show next to a name. */
internal fun shortKeyFingerprint(fingerprint: String): String =
    fingerprint.substringAfter(KEY_FINGERPRINT_PREFIX).take(SHORT_LENGTH)
