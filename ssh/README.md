# ssh

Everything SSH, starting with the Kotlin binding of libssh: the only module that sees libssh. It listens, accepts clients, runs their logins with the rules a public server needs, and hands over the clients that have logged in. From then on a client is bytes in, output out, a graceful close and an end: the window, the order libssh reports things in and the steps of a graceful close stay inside. It knows nothing about the chat: whoever runs it, the program in the root project, decides what a client may do.

## What it offers

The contract is what the package `io.github.dandidev.sshc.ssh` declares `public`; `explicitApi()` makes every declaration say whether it belongs to it. The files at the package root hold it:

| File | Part of the contract |
|---|---|
| `SshServer.kt` | `SshServer`, started by `startSshServer`: the one place to wait, and the logins, which `processLogins` runs and whose finished clients it returns; it also signals the clients that have ended. |
| `LoginListener.kt` | `LoginListener`: what the server tells the program: each `LoginEvent` of a login as it happens (`Auth`, `RequestRefused`, and one `Failed` or `Rejected` for a login that hands over no client), and `error`. `AuthResult`, `RefusedRequest`, `LoginEnd`, `LoginRejection`: what each event says. |
| `RawUsername.kt` | `RawUsername`: a user name as the bytes the client sent, compared by its bytes; `toText()` decodes it as UTF-8 for whoever needs text. |
| `ClientConnection.kt` | `ClientConnection`: a client that has logged in. `Received`: what it sent. `Buffer`: which of its buffers ran full. `MAX_QUEUED_OUTPUT_BYTES`, for tests that measure against it. |

## How to use it

```kotlin
val server = startSshServer(port, hostkey, maxConnections, clock, events, wakeAt = timing::wakeAt) ?: exitProcess(1)
server.alsoWakeOn(shutdownFd)

while (running) {
    server.waitForEvents(if (hasWork || server.hasPendingLoginWork) 0 else timing.timeoutMs())  // -1: no limit
    for (client in server.processLogins()) {
        client.notifyOnActivity { clientsWithInput += client }  // only signals
    }
    for (client in clientsWithInput) {
        val input = client.takeReceived()                  // the bytes, then whether the input ended
        // ... handle it, and client.queue(reply) ...
        client.flush()                                  // what the window takes, outside the handling
        if (client.overflowedBuffer != null || client.isDisconnected) client.closeNow()
    }
}

// at the end, after closing every client:
server.stop()
```

Who calls what, and when:

| Member | Called by the program | Why |
|---|---|---|
| `ipAddress`, `sshUsername`, `keyFingerprint` | once, when the client is handed over | to decide whether it may enter, and as whom |
| `notifyOnActivity(onActivity)` | once, right after | to be told when the client needs a look: input, an end, room in its window for output that waited, a lost connection, a graceful close that ran out of time; at once if something came before |
| `takeReceived()` | after `onActivity` signalled | to get the bytes in order, and the end of input after them |
| `waitForEvents(timeoutMs)` | each round | the one place to wait: 0 not at all, -1 without a limit |
| `wakeAt` (a parameter of `startSshServer`) | by the server, whenever a login's time limit or a graceful close's grace will run out, which nothing signals | so that the program's schedule wakes the loop by then, and the next `processLogins` acts on it |
| `queue(bytes)` | whenever there's output, also while handling input | it only queues |
| `flush()` | after handling, and when `onActivity` signals that the window has room again | it sends what the window takes, and can run libssh's poll |
| `overflowedBuffer` | after `takeReceived` and after `flush` | a full buffer means the client should go |
| `disconnectReason` | when `isDisconnected` is true, before `closeNow` | libssh's explanation of the last error, such as `Socket error: disconnected`; null if it has none. The program logs it for a lost connection |
| `isDisconnected` | after handling, and when `onActivity` signals | `onActivity` also signals a lost connection or a graceful close that ran out of time, which have no other sign |
| `closeGracefully(exitStatus)` | when the user is done | the end the client expects, which it finishes itself |
| `closeNow(exitStatus)` | once per client, at the very end | frees it, and the server stops counting it |

- **One thread.** Every call comes from the same thread, the program's reactor, and so do the calls to `LoginListener` and to `onActivity`. `server.stop` may come from another thread once that one has stopped.
- **Callbacks only signal.** `onActivity` runs inside libssh's poll, which `waitForEvents` and `flush` can run: it must only note that the client needs a look.
- **The program owns what it gets.** Every client `processLogins` returns must be closed by the program; `server.stop` closes only the logins still in progress.
- **The program decides only what is its own.** It gives the server its connection limit; what to do about an `overflowedBuffer` or an end is the program's too. The events only tell, for the log.

## What it hides

In the package `io.github.dandidev.sshc.ssh.internal`, which nothing outside the module can reach:

- every step of a login: the key exchange, public keys only, a 60 s deadline, at most 20 auth requests, at most 16 requests a step, the session channel and the shell, and no pty (`ConnectionTable`, `PendingLogin`, `SshSession` with `SshRequest` and `KeyExchangeStatus`);
- discarding every later SSH request without a reply, so that no client can grow the server's memory;
- a logged-in client's connection (`LibSshConnection`): picking up what was sent before the hand-over, then joining the shared `Poller`; the input, at most 64 KiB, with its end after the bytes even when libssh reports it first; the output the client's window has no room for yet, at most `MAX_QUEUED_OUTPUT_BYTES`; and a graceful close: the exit status, EOF and a close request, then 2 s for the client to close;
- the libssh handles and the order they're freed in: `LibSshServer` with `SshAcceptor` (the `ssh_bind`, with the socket made non-blocking) and `Poller` (the `ssh_event`), `LibSshSession` (the `ssh_session` and its messages), `LibSshChannel` (the `ssh_channel` and its callbacks, behind `SshChannel`).
