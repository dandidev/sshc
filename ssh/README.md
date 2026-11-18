# ssh

Everything SSH, starting with the Kotlin binding of libssh: the only module that sees libssh. It listens, accepts clients, runs their logins with the rules a public server needs, and hands over the clients that have logged in. From then on a client is bytes in, output out, a quit and an end: the window, the order libssh reports things in and the steps of a quit stay inside. It knows nothing about the chat: whoever runs it, the program in the root project, decides what a client may do.

## What it offers

The contract is what the package `io.github.dandidev.sshc.ssh` declares `public`; `explicitApi()` makes every declaration say whether it belongs to it. The files at the package root hold it:

| File | Part of the contract |
|---|---|
| `SshServer.kt` | `SshServer`, started by `openSshServer`: the one place to wait, and the logins, which `advanceLogins` runs and whose finished clients it returns; it also signals the clients that have ended. |
| `SshServerEvents.kt` | `SshServerEvents`: what the server tells the program (`onAuthenticated`, `onLoginDropped`, `onError`). `LoginDropReason`: why a login was dropped. |
| `SshClient.kt` | `SshClient`: a client that has logged in. `ClientInput`: what it sent. `ClientOverflow`: which of its stores ran full. `MAX_UNSENT_BYTES`, for tests that measure against it. |

## How to use it

```kotlin
val server = openSshServer(port, hostkey, maxConnections, clock, events, wakeAt = timing::wakeAt) ?: exitProcess(1)
server.wakeWhenReadable(shutdownFd)

while (running) {
    server.waitForActivity(if (hasWork || server.hasMoreLoginWork) 0 else timing.timeoutMs())  // -1: no limit
    for (client in server.advanceLogins()) {
        client.listen { clientsWithInput += client }    // only signals
    }
    for (client in clientsWithInput) {
        val input = client.takeInput()                  // the bytes, then whether the input ended
        // ... handle it, and client.enqueue(reply) ...
        client.send()                                   // what the window takes, outside the handling
        if (client.overflow != null || client.hasEnded) client.close()
    }
}

// at the end, after closing every client:
server.close()
```

Who calls what, and when:

| Member | Called by the program | Why |
|---|---|---|
| `clientIp`, `username`, `fingerprint` | once, when the client is handed over | to decide whether it may enter, and as whom |
| `listen(onActivity)` | once, right after | to be told when the client needs a look: input, an end, room in its window for output that waited, a lost connection, a quit that ran out of time; at once if something came before |
| `takeInput()` | after `onActivity` signalled | to get the bytes in order, and the end of input after them |
| `waitForActivity(timeoutMs)` | each round | the one place to wait: 0 not at all, -1 without a limit |
| `wakeAt` (a parameter of `openSshServer`) | by the server, whenever a login's time limit or a quit's grace will run out, which nothing signals | so that the program's schedule wakes the loop by then, and the next `advanceLogins` acts on it |
| `enqueue(bytes)` | whenever there's output, also while handling input | it only queues |
| `send()` | after handling, and when `onActivity` signals that the window has room again | it sends what the window takes, and can run libssh's poll |
| `overflow` | after `takeInput` and after `send` | a full store means the client should go |
| `endError` | when `hasEnded` is true, before `close` | libssh's explanation of the last error, such as `Socket error: disconnected`; null if it has none. The program logs it for a lost connection |
| `hasEnded` | after handling, and when `onActivity` signals | `onActivity` also signals a lost connection or a quit that ran out of time, which have no other sign |
| `quit(exitStatus)` | when the user is done | the end the client expects, which it finishes itself |
| `close(exitStatus)` | once per client, at the very end | frees it, and the server stops counting it |

- **One thread.** Every call comes from the same thread, the program's reactor, and so do the calls to `SshServerEvents` and to `onActivity`. `server.close` may come from another thread once that one has stopped.
- **Callbacks only signal.** `onActivity` runs inside libssh's poll, which `waitForActivity` and `send` can run: it must only note that the client needs a look.
- **The program owns what it gets.** Every client `advanceLogins` returns must be closed by the program; `server.close` closes only the logins still in progress.
- **The program decides only what is its own.** It gives the server its connection limit; what to do about an `overflow` or an end is the program's too. The events only tell, for the log.

## What it hides

In the package `io.github.dandidev.sshc.ssh.internal`, which nothing outside the module can reach:

- every step of a login: the key exchange, public keys only, a 60 s deadline, at most 20 auth requests, at most 16 SSH messages a round, the session channel and the shell, and no pty (`Connections`, `Login`, `SshSession` with `SshRequest` and `KeyExchangeStatus`);
- discarding every later SSH request without a reply, so that no client can grow the server's memory;
- a logged-in client's connection (`LoggedInClient`): picking up what was sent before the hand-over, then joining the shared wait; the input, at most 64 KiB, with its end after the bytes even when libssh reports it first (`Inbox`); the output the client's window has no room for yet, at most `MAX_UNSENT_BYTES` (`OutputQueue`); and a quit: the exit status, EOF and a close request, then 2 s for the client to close;
- the libssh handles and the order they're freed in: `LibSshServer` with `SshListener` (the `ssh_bind`, with the socket made non-blocking) and `ActivityWatcher` (the `ssh_event`), `LibSshSession` (the `ssh_session` and its messages), `LibSshChannel` (the `ssh_channel` and its callbacks, behind `SshChannel`).
