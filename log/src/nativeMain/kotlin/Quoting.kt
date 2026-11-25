package io.github.dandidev.sshc.log

import io.github.dandidev.sshc.log.internal.QUOTE
import io.github.dandidev.sshc.log.internal.escaped

/** Returns [value], which a client chose, between quotes that it can't end, for the text of a log line. */
public fun quoted(value: String): String = quoted(value.encodeToByteArray())

/** Returns [bytes], which a client sent, as the other [quoted] does a text, without losing a byte that is none. */
public fun quoted(bytes: ByteArray): String = "$QUOTE${escaped(bytes)}$QUOTE"
