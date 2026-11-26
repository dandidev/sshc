# Architecture

## Modules

```mermaid
flowchart LR
    subgraph root["root project: the program"]
        Main
        EventLoop
        VisitRegistry
        Visit
        UserCommand
        Protections["FloodGuard"]
        ChatView
    end
    subgraph logApi["module log: contract"]
        Log
    end
    subgraph chatApi["module chat: contract"]
        Chat
        User
    end
    subgraph chatImpl["module chat: internal"]
        Room
    end
    subgraph terminalApi["module terminal: contract"]
        Terminal
    end
    subgraph api["module ssh: public API"]
        SshServer
        ClientConnection
    end
    subgraph impl["module ssh: internal"]
        ConnectionTable["ConnectionTable<br/>runs each PendingLogin"]
        LibSshConnection["LibSshConnection<br/>input, output, quit"]
        SshSession
        SshChannel
        LibSshServer["LibSshServer<br/>SshAcceptor owns the ssh_bind<br/>Poller owns the ssh_event"]
        LibSshSession["LibSshSession<br/>owns the ssh_session and the ssh_message"]
        LibSshChannel["LibSshChannel<br/>owns the ssh_channel and its callbacks"]
    end
    Main --> EventLoop
    Main -->|startSshServer| SshServer
    EventLoop --> VisitRegistry
    EventLoop --> SshServer
    VisitRegistry --> Chat
    VisitRegistry --> Visit
    Visit --> ClientConnection
    Visit --> Terminal
    Visit --> User
    Visit --> UserCommand
    UserCommand --> Terminal
    Visit --> Protections
    Visit --> ChatView
    Chat --> Room
    Room --> User
    VisitRegistry --> Log
    Visit --> Log
    EventLoop --> Log
    Main --> Log
    LibSshConnection -.->|implements| ClientConnection
    ConnectionTable --> LibSshConnection
    LibSshConnection --> SshSession
    LibSshConnection --> SshChannel
    LibSshServer -.->|implements| SshServer
    LibSshServer --> ConnectionTable
    ConnectionTable --> Log
    LibSshServer --> Log
    ConnectionTable --> SshSession
    LibSshSession -.->|implements| SshSession
    LibSshChannel -.->|implements| SshChannel
```

Four modules and the program. `chat` is everything chat: its users, room and rules; it knows nothing about SSH or terminals. `terminal` is one person's screen and keyboard. `ssh` is everything SSH, starting with the Kotlin binding of libssh. `log` is the one log of the process. The root project is the program that joins them: `Main` builds the server with `startSshServer()` and the `EventLoop`, and the loop lets each client whose login is done into the chat, through `VisitRegistry`, as a `Visit` that joins its connection to a terminal and a user. The root's functional, screen and load tests test the binary that results.

Each module shows only its contract, described in its README, and keeps everything else in its `internal` package. In [chat/README.md](../chat/README.md), `Chat` lets people in as users. In [terminal/README.md](../terminal/README.md), a `Terminal` turns bytes into lines and shows text above the typed line. In [ssh/README.md](../ssh/README.md), the server runs the logins and hands over clients that have logged in. The `ssh` API has two parts, each for one thing with its own life: `SshServer` waits, accepts clients and runs their logins for as long as the server runs, and `ClientConnection` is a client that has logged in, until it's closed. Inside, `ConnectionTable` runs each login as a `PendingLogin` over the client's `SshSession`, and an `SshChannel` carries the client's bytes. Each internal class owns its libssh handles and frees them in order; nothing else in the API is public, so the compiler keeps the root from the internals, and `checkLibsshBoundary` keeps it from calling libssh directly. The diagrams below show the `ssh` boundary at work, call by call.

## Connection sequence

```mermaid
sequenceDiagram
    participant R as EventLoop (program)
    participant N as ConnectionTable (ssh module)
    participant G as PendingLogin (ssh module)
    participant C as Visit (program)
    participant K as LibSshConnection (ssh module)
    participant S as SshAcceptor (ssh module)
    participant A as LibSshSession (ssh module)
    participant CH as LibSshChannel (ssh module)
    participant L as libssh (C)

    R->>N: awaitEvents(), through SshServer, which after its wait takes the events and then steps the logins
    N->>S: acceptSessionOrNull()
    S->>L: ssh_new()
    L-->>S: ssh_session pointer / NULL
    Note over S,L: native handle allocated: ssh_session
    S->>L: ssh_bind_accept(bind, session)
    L-->>S: SSH_OK / SSH_ERROR
    Note over S,L: on SSH_ERROR: ssh_get_error(bind) is logged, then ssh_free(session) frees the handle
    S->>L: ssh_set_blocking(session, 0)
    S->>L: ssh_get_fd(session), twice
    L-->>S: socket fd, for fcntl O_NONBLOCK and the keepalive options
    S->>A: LibSshSession(handle, poller)
    A->>L: ssh_get_fd(session)
    L-->>A: socket fd
    Note over A,L: the init also calls Poller.addFd(fd), which calls ssh_event_add_fd()
    S-->>N: LibSshSession / null
    Note over N,A: if ConnectionTable already holds maxConnections, it logs the drop and LibSshSession.close() frees the session at once

    N->>G: PendingLogin(session, clock)
    Note over N,G: step() runs once per loop round. Between rounds the EventLoop waits in the poll until the client's socket is readable, see Loop round
    N->>G: step()
    G->>A: continueKeyExchange()
    A->>L: ssh_handle_key_exchange(session)
    L-->>A: SSH_OK / SSH_AGAIN / SSH_ERROR
    A-->>G: Done / Pending / Failed(error)
    G->>A: allowOnlyPublicKeyAuth()
    A->>L: ssh_set_auth_methods(session, SSH_AUTH_METHOD_PUBLICKEY)

    opt the client asks whether its key may be used
        G->>A: nextRequestOrNull()
        A->>L: ssh_message_get(session)
        L-->>A: ssh_message pointer / NULL
        Note over A,L: native handle allocated: ssh_message
        A->>L: ssh_message_type(), ssh_message_subtype(), ssh_message_auth_publickey_state()
        L-->>A: SSH_REQUEST_AUTH, SSH_AUTH_METHOD_PUBLICKEY, SSH_PUBLICKEY_STATE_NONE
        A->>L: ssh_message_auth_user(message)
        L-->>A: user name (char pointer, its bytes copied up to the zero, not decoded), for the log
        A-->>G: SshRequest.PublicKeyAuth.KeyQuery(username)
        G->>A: requestSignature()
        A->>L: ssh_message_auth_reply_pk_ok_simple(message)
        A->>L: ssh_message_free(message)
        Note over A,L: native handle freed: ssh_message
    end

    G->>A: nextRequestOrNull()
    A->>L: ssh_message_get(session)
    L-->>A: ssh_message pointer
    Note over A,L: native handle allocated: ssh_message
    A->>L: ssh_message_type(), ssh_message_subtype(), ssh_message_auth_publickey_state()
    L-->>A: SSH_REQUEST_AUTH, SSH_AUTH_METHOD_PUBLICKEY, SSH_PUBLICKEY_STATE_VALID
    A->>L: ssh_message_auth_user(message)
    L-->>A: user name (char pointer, its bytes copied up to the zero, not decoded)
    A->>L: ssh_message_auth_pubkey(message)
    L-->>A: ssh_key
    A->>L: ssh_get_publickey_hash(key, SSH_PUBLICKEY_HASH_SHA256)
    L-->>A: SSH_OK, hash bytes (out parameter)
    Note over A,L: native memory allocated: hash bytes
    A->>L: ssh_get_fingerprint_hash(SSH_PUBLICKEY_HASH_SHA256, hash)
    L-->>A: "SHA256:..." (char pointer, copied into a Kotlin String)
    Note over A,L: native memory allocated: fingerprint string
    A->>L: ssh_clean_pubkey_hash(hash), ssh_string_free_char(fingerprint)
    Note over A,L: native memory freed: hash bytes, fingerprint string
    A-->>G: SshRequest.PublicKeyAuth.SignedKey(username, fingerprint)
    G->>A: acceptAuthentication()
    A->>L: ssh_message_auth_reply_success(message, 0)
    A->>L: ssh_message_free(message)
    Note over A,L: native handle freed: ssh_message
    Note over G: the key is accepted; the program hears of the person only when the client is handed over, and logs the answer of the chat

    G->>A: nextRequestOrNull()
    A->>L: ssh_message_get(session)
    L-->>A: ssh_message pointer
    Note over A,L: native handle allocated: ssh_message
    A->>L: ssh_message_type(), ssh_message_subtype()
    L-->>A: SSH_REQUEST_CHANNEL_OPEN, SSH_CHANNEL_SESSION
    A-->>G: SshRequest.SessionChannel
    G->>A: acceptChannelOrNull()
    A->>L: ssh_message_channel_request_open_reply_accept(message)
    L-->>A: ssh_channel pointer / NULL
    Note over A,L: native handle allocated: ssh_channel, kept by LibSshSession
    A->>L: ssh_message_free(message)
    Note over A,L: native handle freed: ssh_message
    A->>CH: LibSshChannel(channel)
    A-->>G: LibSshChannel / null

    G->>A: nextRequestOrNull()
    A->>L: ssh_message_get(session)
    L-->>A: ssh_message pointer
    Note over A,L: native handle allocated: ssh_message
    A->>L: ssh_message_type(), ssh_message_subtype()
    L-->>A: SSH_REQUEST_CHANNEL, SSH_CHANNEL_REQUEST_SHELL
    A-->>G: SshRequest.ShellRequest
    G->>A: acceptShell()
    A->>L: ssh_message_channel_request_reply_success(message)
    A->>L: ssh_message_free(message)
    Note over A,L: native handle freed: ssh_message
    G->>A: discardFurtherRequests()
    A->>L: ssh_set_message_callback(session, discardSshMessage)
    G-->>N: LoginProgress.Completed(channel, username, fingerprint)
    N->>K: LibSshConnection(session, ready, ...), then startReading()
    K->>A: startReading(client), through SshSession
    A->>CH: setListener(client)
    Note over CH: native memory allocated: callback struct on nativeHeap, StableRef to the LibSshConnection
    CH->>L: ssh_set_channel_callbacks(channel, callbacks)
    loop until nothing is waiting
        A->>CH: readAvailableOrNull()
        CH->>L: ssh_channel_read_nonblocking(channel, buffer)
        L-->>CH: byte count / 0 / negative on error
        CH-->>A: ByteArray / null, given to the client's onData
    end
    A->>CH: isEof
    CH->>L: ssh_channel_is_eof(channel)
    L-->>CH: non-zero / 0
    CH-->>A: true / false, and the client's onEof if true
    A->>L: joinPoller(): ssh_event_remove_fd(event, fd), ssh_event_add_session(event, session), through Poller
    N-->>R: SshEvent.LoggedIn with the LibSshConnection as a ClientConnection, then what the client sent right after the shell request
    Note over R: VisitRegistry.openOrNull() proposes a ChatCommand.Join and Chat.apply answers with an Admission: a refused person is told why and closed with exit status 1

    R->>C: Visit(client, user, ...), with a new Terminal
    Note over CH,L: still allocated: ssh_session, ssh_channel, the callback struct and the StableRef. LibSshSession.close() frees them: ssh_event_remove_session, ssh_channel_close, ssh_channel_free, the callback struct, the StableRef, ssh_disconnect, ssh_free
```

`ConnectionTable` starts a login: `SshAcceptor.acceptSessionOrNull()` allocates the `ssh_session` handle with `ssh_new()` and hands it to `LibSshSession`, and from then on `PendingLogin` and, once the login is done, the `LibSshConnection` reach libssh only through `LibSshSession` and `LibSshChannel`, getting only Kotlin values back (`Done`, `Pending` or `Failed`, a `SshRequest`, a `LibSshChannel`, a `ByteArray`). Each client request is an `ssh_message` that `ssh_message_get()` allocates and `LibSshSession` frees right after answering it, and the hash and fingerprint string are freed in the same function, while the `ssh_session`, the `ssh_channel`, the callback struct and the `StableRef` live until `LibSshSession.close()` frees them at the end of the connection. The diagram shows the usual order in one go, but the login really spreads over several `step()` calls as the client's data arrives: when the key exchange answers `Pending` or no request is waiting, `PendingLogin` asks `isConnected` (`ssh_is_connected()`) to tell waiting from a lost connection, and whether the probe (`opt`) comes depends on the client. Not clear from the code: who frees the user name from `ssh_message_auth_user()` and the key from `ssh_message_auth_pubkey()`, since our code never does and assumes they belong to the `ssh_message`, copying the name into a Kotlin `String` before `ssh_message_free()`.

## Loop round

```mermaid
sequenceDiagram
    participant R as EventLoop (program)
    participant N as ConnectionTable (ssh module)
    participant C as Visit (program)
    participant K as LibSshConnection (ssh module)
    participant SS as ShutdownSignal (program)
    participant P as Poller (ssh module)
    participant CH as LibSshChannel (ssh module)
    participant L as libssh (C)

    Note over R,P: before the loop, startSshServer() watches the listener and Main's alsoWakeOn(ShutdownSignal.fd) the shutdown pipe
    P->>L: ssh_event_add_fd(event, fd, POLLIN, onReadable), once for each

    loop every round, until shutdown
        Note over R: timeout is 0 if a user has events waiting, otherwise WAIT_WITHOUT_LIMIT
        R->>N: awaitEvents(timeout), through SshServer and LibSshServer
        N->>K: flush(), for each handed-over client
        Note over K,L: a client with queued output writes what its window takes through LibSshChannel.writeSomeOrNull, which first polls without waiting (ssh_event_dopoll with timeout 0) so that another connection's end is read before the write (ssh_channel_write, which can run the poll and the callbacks); past MAX_QUEUED_OUTPUT_BYTES it notes an output overflow, and a failed write notes the end
        Note over N: shortenedTimeoutMs(timeout): 0 if a login has more work or a client has something to report; otherwise no longer than until the earliest time a login or a quit runs out, plus the slack
        N->>P: waitForEvents(the shortened timeout)
        P->>L: ssh_event_dopoll(event, timeout)
        Note over P,L: returns when a watched fd is readable or the timeout ends. Watched: the shutdown pipe, the listener, the socket of each login, and each chatting session as a whole
        opt a chatting client got data, an EOF, a closed channel or room in its window
            L->>CH: onData / onEof / onClose / onWindowOpen (C callback, inside the poll)
            CH->>K: onData(bytes) / onEof() / onChannelClose() / onWindowOpen()
            Note over K: only stores: the bytes, the end of input, an input overflow, the channel's end. A window that opens stores nothing, as the next awaitEvents sends first
        end
        Note over P,L: a readable fd that is only watched (the pipe, the listener, a login's socket) runs onReadable, which returns 0
        L-->>P: a status code, which the Poller ignores
        P-->>N: returns
        Note over N,L: a session libssh failed while polling gives no callback: the poll returned -1 and closed its socket
        N->>K: takeEvents(), for each handed-over client: its overflows, what it sent, then its end once, found also by asking isConnected or whether a quit has run out
        Note over N: then accepts one waiting client if the limit allows, and calls step() on every login; a finished one becomes a LibSshConnection, with LoggedIn and what it sent right after the shell request
        Note over R,N: a poll of the listener without waiting tells whether a client is waiting; what happens to a new session is in Connection sequence
        N-->>R: the events, in order

        R->>SS: tryConsumeShutdownRequest(), which is ShutdownSignal.tryConsumeRequest()
        Note over SS: reads the pipe, where the C signal handler writes a byte on SIGINT or SIGTERM
        SS-->>R: true / false
        opt true
            Note over R: lets in the clients of this round's LoggedIn, so they hear of it too, leaves the loop, and VisitRegistry.shutDownAll() tells every person and closes every visit; Main's server.stop() then closes the logins in progress
        end

        R->>C: handle(event), for each event in order: LoggedIn makes a user with a visit through VisitRegistry.openOrNull(), unless the chat refuses its name; Received goes to processReceived(), Overflowed to handleOverflow(), Ended to endConnection(); then VisitRegistry.closeIfOver()
        Note over R,C: during the round the room posts events to users (a join, a message, a departure), which adds them to usersWithEvents, and a visit that quits sends what waited, then the exit status
        R->>C: serveEvents(): showEvents(), for the visit of each user in usersWithEvents; the output only queues, and the next awaitEvents sends it
    end
```

The `EventLoop` sleeps in exactly one place, `SshServer.awaitEvents()`, which the `Poller` carries out with libssh's `ssh_event_dopoll()`: it wakes when the shutdown pipe, the listener, a login's socket or a chatting session becomes readable, or when the timeout ends. Before it waits, it sends what each client's window takes of the output queued since the last round, so the program never sends anything itself and nothing is sent from inside the poll. The loop asks for 0 if a user has events waiting, otherwise for no limit (`WAIT_WITHOUT_LIMIT`, -1), and the `ssh` module shortens it (`ConnectionTable.shortenedTimeoutMs`): to 0 if a login has more work or a client has something to report, as when a write ran the callbacks, otherwise to the time until the earliest deadline plus the slack (`WAKE_SLACK`, 250 ms), rounded up to a whole millisecond. There is no periodic check: whatever the loop must act on either signals or has a deadline in the `ssh` module. For a chatting session libssh runs the C callbacks inside the poll, and they only store what they report in the `LibSshConnection`; after the poll `takeEvents` turns it into events. A connection libssh failed while polling gives no callback, so `takeEvents` also asks every handed-over client whether its connection has ended or its quit has run out, and reports each end once. **The timing.** Only two times run out without a signal, and both are the `ssh` module's: a login's 60 s limit (`PendingLogin.deadline`) and a quit's 2 s grace (`LibSshConnection.graceDeadline`). Each stays with its login or client, so the `ConnectionTable` reads them from its lists before every wait, and a time goes away with what it belongs to; a grace stops counting once its end has been reported. The wait ends a slack after the earliest, never before it, so times within the slack of one another, such as ten logins 3 ms apart, are dealt with in one wake. At each wake the owners look at their own deadlines (`PendingLogin.step`, `LibSshConnection.takeEvents`), so a wake for nothing does no harm. After the poll the round always runs the same steps in the same order, whatever woke it, and each step finds its own work: the clients' events and the logins inside the server, the shutdown pipe, the events one by one, then the users with events. The pipe is the only part of the loop libssh doesn't own: the C signal handler writes a byte into it, and libssh's poll only notices that its read end is readable.

## What libssh tells of a lost connection

Measured with a throwaway probe (libssh 0.12.2; the patch is not kept): the log of `ssh_event_dopoll` (return code, time), an `ssh_event_add_fd` callback on each chatting client's own socket, the channel's EOF, close and `write_wontblock` callbacks, and the moment `isDisconnected` turned true; against the real server binary, with a user chatting beside Alice. Times are to within 40 ms, the step of the test client's own waiting.

| What Alice's side does | What the program gets | When |
|---|---|---|
| Ctrl-D (channel EOF) | `onEof`, and the socket callback with `POLLIN` | at once, `ssh_event_dopoll` returns 0 |
| `shutdown` of the socket (FIN) | `ssh_event_dopoll` returns -1 once; no `onEof`, no `onClose`; no `POLLHUP` or `POLLRDHUP` to the socket callback | at once |
| reset (RST, `SO_LINGER` 0 and close) | the same as for FIN | at once |

- **The signal is the poll's return code,** not a callback: libssh's own poll of the session reads the end of the connection, fails the session and closes the socket, all inside `ssh_event_dopoll`, so a callback on the same fd sees only `POLLNVAL` (0x20) afterwards. A return of -1 doesn't say which session failed; `ssh_is_connected` of each tells.
- **How the program uses it:** the loop used to ignore the return code and notice 328 ms (FIN) and 327 ms (RST) later, when its 500 ms housekeeping came round (up to 500 ms). It now doesn't look at the code: each round, right after the poll, each handed-over client is asked once (`LibSshConnection.takeEvents`, one `ssh_is_connected` each), so the client is served in the round the poll returned, and the housekeeping is gone.
- **A second callback on a session's fd works** (it got `POLLIN` for data), but libssh closes the socket without removing it, and the leftover registration then reports `POLLNVAL` on every poll, about 5800 times in 0.3 s, until it is removed. Anything added for a session has to be removed with it.
- **`write_wontblock` does fire when a full window opens again:** it came with the size that fits (1 048 657 and 1 970 544 bytes in the window test, after the client read), and at the start of each channel with the whole window (2 097 152). The program used to retry output that waited for room on this callback; now the poll it comes in wakes the loop, and the next `awaitEvents` sends first, not on a timer; the functional test `output beyond the window waits and arrives complete` fails without it.
- **Not measured:** a real OpenSSH client killed with `kill -9` (the kernel sends the same FIN or RST, so the first two rows are assumed to hold); a socket the kernel failed by keepalive or `TCP_USER_TIMEOUT` (needs a cut network; assumed to come through the same -1, not shown); what the return codes other than 0 and -1 mean (1 was returned during the `POLLNVAL` storm only).

- **A write fails an innocent session unless the ends are read first (found 2026-11-21, pinned in `SshChannelWriteTest`):** `ssh_channel_write` runs libssh's poll on the whole shared `ssh_event`. When another session's connection has ended and no `ssh_event_dopoll` has read that yet, the first session written to twice (a session no poll has covered since it joined the event: once) is failed by it: the write returns -1 and every later write and read of that session fails, while `ssh_is_connected` says connected, `ssh_get_error` is empty (`ssh_get_status` has `SSH_CLOSED_ERROR`) and the socket lives. The program took the -1 for a channel that failed and ended the visit as `Lost;...;no error`. `LibSshChannel.writeSomeOrNull` now polls the shared event (an `ssh_event_dopoll` with timeout 0, which reads the end and returns -1, and after which the writes succeed) before each write, which `LibSshChannelTest` checks. Not removed: the moment between that poll and the write, and what a write inside the poll's callbacks does. A session outside the event is not affected either, which is the other way out that was measured.
