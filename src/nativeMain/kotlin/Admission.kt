package io.github.dandidev.sshc

import kotlin.time.Duration

// Handshakes count too: an unauthenticated peer holds a socket and a slot just the same.
private const val MAX_CONNECTIONS = 256
private const val MAX_CONNECTIONS_PER_IP = 16

// Decides whether a new connection may start at all.
class Admission {
    private val connectAttempts = PerSourceLimiter(CONNECT_BURST, CONNECTS_PER_SECOND)

    fun allows(ip: String, totalConnections: Int, connectionsFromIp: Int, now: Duration): Boolean {
        val withinRate = connectAttempts.tryTake(ip, now) // every attempt counts, even a refused one
        return withinRate && totalConnections < MAX_CONNECTIONS && connectionsFromIp < MAX_CONNECTIONS_PER_IP
    }
}
