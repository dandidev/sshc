# Architecture

## Modules

```mermaid
flowchart LR
    subgraph program
        EventLoop --> VisitRegistry --> Visit
    end
    subgraph ssh
        SshApi --> LibSshServer
        LibSshServer --> LoginHandler --> PendingLogin
        LibSshServer --> ClientHandler --> LibSshConnection
        LibSshServer --> SshAcceptor
        LibSshServer --> Poller
        PendingLogin --> LibSshSession
        LibSshConnection --> LibSshChannel
    end
    subgraph chat
        ChatApi --> Chat --> Room
    end
    program --> SshApi
    program --> ChatApi
    Visit --> Terminal
```

`SshApi` and `ChatApi` are objects and the only way into their modules. `LibSshServer` and `Chat` are `open`, so tests can replace them, the program's too ([testing.md](testing.md)). `checkLibsshBoundary` keeps libssh out of the program.

## One round of the server

`LibSshServer.awaitEvents`:
1. `ClientHandler.flush`: writes what each client's window takes.
2. `Poller`: `ssh_event_dopoll`, shortened to 0 if there is work, or to the earliest deadline (login limit, quit grace) plus 250 ms. libssh's callbacks run here and only store.
3. Accepts at most one client; over the limit it is closed.
4. `LoginHandler.step`: each login goes on; a finished one moves to `ClientHandler`.
5. `ClientHandler.takeEvents`: login, overflows, input, end.

## libssh behaviour the design relies on

Measured with libssh 0.12.2; each is pinned by a test in `ssh/src/nativeTest/kotlin/behaviour`.

- **A session logging in stays out of the shared `ssh_event`;** it joins once the login is done, after what already arrived was read.
- **`SshAcceptor` sets `O_NONBLOCK` itself,** and the keepalive options: idle 60 s, 3 checks 10 s apart, 90 s for unacknowledged data.
- **After the login every other SSH request is discarded unanswered,** so a client can't grow the server's memory.
- **`ssh_channel_write` runs libssh's poll,** so input handling only queues output; it is sent outside the callbacks.
- **A write can fail an innocent session** while another session's end is unread: the write returns -1 although `ssh_is_connected` says connected. `LibSshChannel` polls with timeout 0 before each write. The moment between the two stays open.
- **A lost connection gives no callback:** the poll returns -1 and closes the socket. So after each poll every client is asked `ssh_is_connected`. A second callback left on a session's fd then reports `POLLNVAL` on every poll until removed.
- **The window takes only what fits;** the rest waits, and goes out before the next wait.
- **The end of input can be reported before bytes libssh still holds,** so it is given after them.
- **Not measured:** a socket failed by keepalive, and `kill -9` of a real OpenSSH client (assumed to be FIN or RST).

## Signals

The C handler in `shutdownsignal.def` writes a byte to a pipe; `SshApi` wakes on it (`wakeFd`). It is C only: a Kotlin `staticCFunction` can crash a thread that is still starting.
