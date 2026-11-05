package io.github.dandidev.sshc

import kotlin.time.Duration

// Logins in progress count too: an unauthenticated client holds a socket and a slot just the same.
internal const val DEFAULT_MAX_CONNECTIONS = 256
internal const val MAX_CONNECTIONS_PER_IP = 16

// Each connection that reaches the chat is announced to everyone, so reconnecting is a way to spam.
internal const val CONNECT_BURST = 20
internal const val CONNECTS_PER_SECOND = 0.2

/**
 * Decides whether a new connection may start at all.
 *
 * It exists because anyone can connect to a public server: its limits keep one source, or many,
 * from using up the server's sockets before they have proved anything.
 */
internal class Admission(
    private val maxConnections: Int = DEFAULT_MAX_CONNECTIONS,
    private val maxConnectionsPerIp: Int = MAX_CONNECTIONS_PER_IP,
    connectBurst: Int = CONNECT_BURST,
    connectsPerSecond: Double = CONNECTS_PER_SECOND,
) {
    private val connectAttempts = PerSourceLimiter(connectBurst, connectsPerSecond)

    /**
     * Whether a connection from [ip] may start at time [now], given the [totalConnections] the server
     * holds and the [connectionsFromIp] that [ip] holds. Every call counts as an attempt.
     */
    fun tryAdmit(ip: String, totalConnections: Int, connectionsFromIp: Int, now: Duration): Boolean {
        val withinRate = connectAttempts.tryTake(ip, now)
        return withinRate && totalConnections < maxConnections && connectionsFromIp < maxConnectionsPerIp
    }
}
