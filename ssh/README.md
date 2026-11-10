# ssh

Everything SSH, starting with the Kotlin binding of libssh: the only module that sees libssh. It listens, accepts clients, runs their logins with the rules a public server needs, and hands over the clients that have logged in, with the channel they chat on. It knows nothing about the chat: whoever runs it, the program in the root project, decides what a logged-in client may do.

## What it offers

The contract is what the package `io.github.dandidev.sshc.ssh` declares `public`; `explicitApi()` makes every declaration say whether it belongs to it. The files at the package root hold it:

| File | Part of the contract |
|---|---|
| `SshServer.kt` | `SshServer`, started by `openSshServer`: the one place to wait, and the logins, which `advanceLogins` runs and whose finished clients it returns. |
| `SshServerEvents.kt` | `SshServerEvents`: what the server asks of the program (`mayConnect`) and tells it (`onAuthenticated`, `onLoginDropped`, `onError`). `LoginDropReason`: why a login was dropped. |
| `SshClient.kt` | `SshClient`: a client that has logged in, who it is, its channel and its connection. |
| `SshChannel.kt` | `SshChannel`: the chat's bytes, read and sent. `SshChannelEvents`: what a channel reports. |

## How to use it

```kotlin
val server = openSshServer(port, hostkey, clock, events) ?: exitProcess(1)
server.wakeWhenReadable(shutdownFd)

while (running) {
    server.waitForActivity(if (hasWork || server.hasMoreLoginWork) 0 else timeoutMs)
    for (client in server.advanceLogins()) {
        client.channel.listen(channelEvents)   // only stores and signals
        // read what was waiting with client.channel.readWaitingOrNull(), then:
        client.joinWatcher()
    }
    // send with client.channel.sendSomeOrNull(bytes), outside the channel's callbacks
}

// at the end, after closing every client:
server.close()
```

- **One thread.** Every call comes from the same thread, the program's reactor, and so do the calls to `SshServerEvents` and `SshChannelEvents`. `close` may come from another thread once that one has stopped.
- **The program owns what it gets.** Every client `advanceLogins` returns must be closed by the program, which also stops it counting as a connection; `server.close` closes only the logins still in progress.
- **The program decides only what is its own.** `mayConnect` gets the counts the server keeps, logins and handed-over clients alike, and answers with the program's limits. The other events only tell, for the log.
- **Callbacks only store and signal.** `SshChannelEvents` runs inside libssh's poll, which `waitForActivity` and sending can run: never send from one.
- **Joining the shared wait comes last.** A handed-over client is watched only by its socket until `joinWatcher`; reading what was waiting before that keeps the reading's poll its own.

## What it hides

In the package `io.github.dandidev.sshc.ssh.internal`, which nothing outside the module can reach:

- every step of a login: the key exchange, public keys only, a 60 s deadline, at most 20 auth requests, at most 16 SSH messages a round, the session channel and the shell, and no pty (`Logins`, `Login`, `SshSession` with `SshRequest` and `KeyExchangeStatus`);
- discarding every later SSH request without a reply, so that no client can grow the server's memory;
- the libssh handles and the order they're freed in: `LibSshServer` with `SshListener` (the `ssh_bind`, with the socket made non-blocking) and `ActivityWatcher` (the `ssh_event`), `LibSshSession` (the `ssh_session` and its messages), `LibSshChannel` (the `ssh_channel` and its callbacks).
