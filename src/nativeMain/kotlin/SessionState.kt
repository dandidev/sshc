package io.github.dandidev.sshc

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.StableRef
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import libssh.ssh_channel
import libssh.ssh_channel_callbacks_struct
import libssh.ssh_session
import kotlin.time.Duration
import kotlin.time.TimeSource

@OptIn(ExperimentalForeignApi::class)
class SessionState(
    val session: ssh_session?,
    val channel: ssh_channel,
    var nick: String,
    var id: String,
    val peerIp: String,
) {
    var state: ConnState = ConnState.READY
    val lineBuf = StringBuilder()
    val escapes = EscapeFilter()
    val utf8 = Utf8Decoder()
    var columns = DEFAULT_TERMINAL_COLUMNS
    var inputWidth = 0 // columns the prompt and input occupy on the user's screen right now
    var ref: StableRef<SessionState>? = null
    var cbPtr: CPointer<ssh_channel_callbacks_struct>? = null
    val outbound = Channel<String>(64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    var color: String = COLORS.values.random()

    // Covers everything that reaches the hub, since /nick also broadcasts. Reactor thread only.
    private val connectedAt = TimeSource.Monotonic.markNow()
    private val messageTokens = TokenBucket(MESSAGE_BURST, MESSAGES_PER_SECOND, Duration.ZERO)

    fun tryTakeMessageToken(): Boolean = messageTokens.tryTake(connectedAt.elapsedNow())
}