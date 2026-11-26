# ssh

Everything SSH, starting with the Kotlin binding of libssh: the only module that sees libssh. It listens, accepts clients, runs their logins with the rules a public server needs, and hands over the clients that have logged in. From then on a client is bytes in, output out, a graceful close and an end: the window, the order libssh reports things in and the steps of a graceful close stay inside. It logs the logins and what it can't do itself, through the module `log`. It knows nothing about the chat: whoever runs it, the program in the root project, decides what a client may do.

## What it offers

The contract is what the package `io.github.dandidev.sshc.ssh` declares `public`; `explicitApi()` makes every declaration say whether it belongs to it. The files at the package root hold it:

| File | Part of the contract |
|---|---|
| `SshServer.kt` | `SshServer`, started by `startSshServer`: the one place to wait, `awaitEvents`, which sends the queued output, keeps the server's own deadlines, runs the logins and reports what happened. `WAIT_WITHOUT_LIMIT`. |
| `SshEvent.kt` | `SshEvent`: what happened to a client, `LoggedIn`, `Received`, `Overflowed` or `Ended`. |
| `RawUsername.kt` | `RawUsername`: a user name as the bytes the client sent, compared by its bytes; `toText()` decodes it as UTF-8 for whoever needs text. |
| `ClientConnection.kt` | `ClientConnection`: a client that has logged in. `Buffer`: which of its buffers ran full. `MAX_QUEUED_OUTPUT_BYTES`, for tests that measure against it. |

## How to use it

```kotlin
val server = startSshServer(port, hostkey, maxConnections, clock) ?: exitProcess(1)
server.alsoWakeOn(shutdownFd)

while (running) {
    // sends the queued output, waits (less if a deadline of its own comes first), and says what happened
    for (event in server.awaitEvents(if (hasWork) 0 else WAIT_WITHOUT_LIMIT)) when (event) {
        is SshEvent.LoggedIn -> clients += event.client                        // the program's from now on
        is SshEvent.Received -> event.client.queue(replyTo(event.chunks))      // only queues
        is SshEvent.Overflowed, is SshEvent.Ended -> event.client.closeNow()
    }
}

// at the end, after closing every client:
server.stop()
```

Who calls what, and when:

| Member | Called by the program | Why |
|---|---|---|
| `awaitEvents(timeoutMs)` | each round | the one place to wait: 0 not at all, `WAIT_WITHOUT_LIMIT` (-1) without a limit. It first sends what each client's window takes of its queued output; it waits less on its own when a login's time limit or a graceful close's grace runs out sooner, which nothing signals, and not at all when something waits to be reported or a login has more to do. It returns what happened, for each client in order: `LoggedIn` first, then `Overflowed`, `Received` and `Ended`, each `Overflowed` and the `Ended` once |
| `clientAddress`, `sshUsername`, `keyFingerprint` | once, at `LoggedIn` | to decide whether it may enter, and as whom |
| `queue(bytes)` | whenever there's output | it only queues; the next `awaitEvents` sends it |
| `closeGracefully(exitStatus)` | when the user is done | it sends what fits of the output, then the end the client expects, which it finishes itself; `Ended` follows |
| `closeNow(exitStatus)` | once per client, at the very end | it sends what fits, then frees it, and the server stops counting it |

- **One thread.** Every call comes from the same thread, the program's reactor. `server.stop` may come from another thread once that one has stopped.
- **Callbacks only store.** libssh's callbacks run inside its poll, which `awaitEvents` runs; they store what they report, and `awaitEvents` turns it into events after the poll, so the program never runs inside the poll.
- **The program owns what it gets.** Every client a `LoggedIn` hands over must be closed by the program; `server.stop` closes only the logins still in progress.
- **The program decides only what is its own.** It gives the server its connection limit; what to do about an `Overflowed` or an `Ended` is the program's too.
- **`ssh` logs its own part:** each request to authenticate, each refused request, each login that ends without handing over a client, that it is listening, and, as errors, that it can't listen or accept. Whoever runs it starts the log thread (`LogOutput.start`) before the server.

## What it hides

In the package `io.github.dandidev.sshc.ssh.internal`, which nothing outside the module can reach:

- every step of a login: the key exchange, public keys only, a 60 s deadline, at most 20 auth requests, at most 16 requests a step, the session channel and the shell, and no pty (`ConnectionTable`, `PendingLogin`, `SshSession` with `SshRequest` and `KeyExchangeStatus`);
- discarding every later SSH request without a reply, so that no client can grow the server's memory;
- a logged-in client's connection (`LibSshConnection`): picking up what was sent before the hand-over, then joining the shared `Poller` (`LibSshSession.startReading`); the input, at most 64 KiB, with its end after the bytes even when libssh reports it first; the output the client's window has no room for yet, at most `MAX_QUEUED_OUTPUT_BYTES`; and a graceful close: the exit status, EOF and a close request, then 2 s for the client to close;
- the libssh handles and the order they're freed in: `LibSshServer` with `SshAcceptor` (the `ssh_bind`, with the socket made non-blocking) and `Poller` (the `ssh_event`), `LibSshSession` (the `ssh_session` and its messages), `LibSshChannel` (the `ssh_channel` and its callbacks, behind `SshChannel`, polling the shared event before each write so that another connection's unread end can't fail it).
