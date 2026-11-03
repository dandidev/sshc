package io.github.dandidev.sshc

import kotlin.time.Duration

// Handshakes count too: an unauthenticated peer holds a socket and a slot just the same.
private const val MAX_CONNECTIONS = 256
private const val MAX_CONNECTIONS_PER_IP = 16

// Each connection that reaches the chat is announced to everyone, so reconnecting is a way to spam.
internal const val CONNECT_BURST = 20
internal const val CONNECTS_PER_SECOND = 0.2

/**
 * Decides whether a new connection may start at all.
 *
 * It exists because anyone can connect to a public server: its limits keep one source, or many,
 * from using up the server's sockets before they have proved anything.
 */
class Admission {
    private val connectAttempts = PerSourceLimiter(CONNECT_BURST, CONNECTS_PER_SECOND)

    fun allows(ip: String, totalConnections: Int, connectionsFromIp: Int, now: Duration): Boolean {
        val withinRate = connectAttempts.tryTake(ip, now) // every attempt counts, even a refused one
        return withinRate && totalConnections < MAX_CONNECTIONS && connectionsFromIp < MAX_CONNECTIONS_PER_IP
    }
}
