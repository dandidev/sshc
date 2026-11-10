package io.github.dandidev.sshc.ssh

/** A channel that a login only opens and hands over: nothing in these tests reads from it or sends on it. */
internal class StubSshChannel : SshChannel {
    override val hasInputEnded = false

    override fun listen(events: SshChannelEvents) {}

    override fun readWaitingOrNull(): ByteArray? = null

    override fun sendSomeOrNull(bytes: ByteArray): Int = bytes.size

    override fun sendExitStatus(status: Int) {}

    override fun sendEof() {}

    override fun sendClose() {}
}
