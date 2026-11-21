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
        ServerEvents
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
        SshServerEvents
        SshClient
    end
    subgraph impl["module ssh: internal"]
        Connections["Connections<br/>runs each Login"]
        LoggedInClient["LoggedInClient<br/>input, output, quit"]
        SshSession
        SshChannel
        LibSshServer["LibSshServer<br/>SshListener owns the ssh_bind<br/>ActivityWatcher owns the ssh_event"]
        LibSshSession["LibSshSession<br/>owns the ssh_session and the ssh_message"]
        LibSshChannel["LibSshChannel<br/>owns the ssh_channel and its callbacks"]
    end
    Main --> EventLoop
    Main -->|openSshServer, wakeAt| SshServer
    Main -->|"timingFor(REACTOR_MODE)"| LoopTiming
    EventLoop --> VisitRegistry
    EventLoop --> SshServer
    EventLoop --> LoopTiming
    ScheduledTiming -.->|implements| LoopTiming
    PollingTiming -.->|implements| LoopTiming
    ScheduledTiming --> WakeSchedule
    VisitRegistry -->|wakeAt| LoopTiming
    Connections -.->|wakeAt| LoopTiming
    VisitRegistry --> Chat
    VisitRegistry --> Visit
    Visit --> SshClient
    Visit --> Terminal
    Visit --> User
    Visit --> UserCommand
    UserCommand --> Terminal
    Visit --> Protections
    Visit --> ChatView
    Chat --> Room
    Room --> User
    ServerEvents -.->|implements| SshServerEvents
    LoggedInClient -.->|implements| SshClient
    Connections --> LoggedInClient
    LoggedInClient --> SshSession
    LoggedInClient --> SshChannel
    LibSshServer -.->|implements| SshServer
    LibSshServer --> Connections
    Connections --> SshServerEvents
    Connections --> SshSession
    LibSshSession -.->|implements| SshSession
    LibSshChannel -.->|implements| SshChannel
```

Three modules and the program. `chat` is everything chat: its users, room and rules; it knows nothing about SSH or terminals. `terminal` is one person's screen and keyboard. `ssh` is everything SSH, starting with the Kotlin binding of libssh. The root project is the program that joins them: `Main` builds the server with `openSshServer()` and the `EventLoop`, and the loop lets each client whose login is done into the chat, through `VisitRegistry`, as a `Visit` that joins its connection to a terminal and a user. The root's functional, screen and load tests test the binary that results.

Each module shows only its contract, described in its README, and keeps everything else in its `internal` package. In [chat/README.md](../chat/README.md), `Chat` lets people in as users. In [terminal/README.md](../terminal/README.md), a `Terminal` turns bytes into lines and shows text above the typed line. In [ssh/README.md](../ssh/README.md), the server runs the logins and hands over clients that have logged in. The `ssh` API has three groups, each for one thing with its own life: `SshServer` waits, accepts clients and runs their logins for as long as the server runs, and asks the program, through `SshServerEvents`, who may connect and tells it what its log needs; `SshClient` is a client that has logged in, until it's closed; and `SshChannel` carries that client's bytes. Inside, `Connections` runs each login as a `Login` over the client's `SshSession`. Each internal class owns its libssh handles and frees them in order; nothing else in the API is public, so the compiler keeps the root from the internals, and `checkLibsshBoundary` keeps it from calling libssh directly. The diagrams below show the `ssh` boundary at work, call by call.

## Connection sequence

```mermaid
sequenceDiagram
    participant R as EventLoop (program)
    participant N as Connections (ssh module)
    participant G as Login (ssh module)
    participant C as Visit (program)
    participant K as LoggedInClient (ssh module)
    participant S as SshListener (ssh module)
    participant A as LibSshSession (ssh module)
    participant CH as LibSshChannel (ssh module)
    participant L as libssh (C)

    R->>N: advanceLogins(), through SshServer
    N->>S: acceptOrNull()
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
    Note over A,L: the init also calls ActivityWatcher.watch(fd), which calls ssh_event_add_fd()
    S-->>N: LibSshSession / null
    Note over N,A: if Connections already holds maxConnections, it tells SshServerEvents.onLoginDropped(TOO_MANY_CONNECTIONS) and LibSshSession.close() frees the session at once

    N->>G: Login(session, events, clock)
    Note over N,G: advance() runs once per loop round. Between rounds the EventLoop waits in the poll until the client's socket is readable, see Loop round
    N->>G: advance()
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
        A-->>G: SshRequest.PublicKeyAuth.Probe
        G->>A: askForSignature()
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
    L-->>A: user name (char pointer, copied into a Kotlin String)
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
    A-->>G: SshRequest.PublicKeyAuth.Signed(username, fingerprint)
    G->>A: acceptAuth()
    A->>L: ssh_message_auth_reply_success(message, 0)
    A->>L: ssh_message_free(message)
    Note over A,L: native handle freed: ssh_message
    Note over G: tells SshServerEvents.onAuthenticated(username, fingerprint), which the program logs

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
    A-->>G: SshRequest.Shell
    G->>A: acceptShell()
    A->>L: ssh_message_channel_request_reply_success(message)
    A->>L: ssh_message_free(message)
    Note over A,L: native handle freed: ssh_message
    G->>A: discardRequests()
    A->>L: ssh_set_message_callback(session, discardSshMessage)
    G-->>N: LoginStatus.Ready(channel, username, fingerprint)
    N->>K: LoggedInClient(session, ready, ...), then start()
    K->>CH: listen(client)
    Note over CH: native memory allocated: callback struct on nativeHeap, StableRef to the LoggedInClient
    CH->>L: ssh_set_channel_callbacks(channel, callbacks)
    loop until nothing is waiting
        K->>CH: readWaitingOrNull()
        CH->>L: ssh_channel_read_nonblocking(channel, buffer)
        L-->>CH: byte count / 0 / negative on error
        CH-->>K: ByteArray / null, kept as the client's input
    end
    K->>CH: hasInputEnded
    CH->>L: ssh_channel_is_eof(channel)
    L-->>CH: non-zero / 0
    CH-->>K: true / false
    K->>A: joinWatcher()
    A->>L: ssh_event_remove_fd(event, fd), ssh_event_add_session(event, session), through ActivityWatcher
    N-->>R: the LoggedInClient, as an SshClient
    Note over R: VisitRegistry.open() asks Chat.join(): a refused name is told why and closed with exit status 1

    R->>C: Visit(client, user, ...), with a new Terminal
    R->>K: listen(onActivity), which signals at once if input is already waiting
    Note over CH,L: still allocated: ssh_session, ssh_channel, the callback struct and the StableRef. LibSshSession.close() frees them: ssh_event_remove_session, ssh_channel_close, ssh_channel_free, the callback struct, the StableRef, ssh_disconnect, ssh_free
```

`Connections` starts a login: `SshListener.acceptOrNull()` allocates the `ssh_session` handle with `ssh_new()` and hands it to `LibSshSession`, and from then on `Login` and, once the login is done, the `LoggedInClient` reach libssh only through `LibSshSession` and `LibSshChannel`, getting only Kotlin values back (`Done`, `Pending` or `Failed`, a `SshRequest`, a `LibSshChannel`, a `ByteArray`). Each client request is an `ssh_message` that `ssh_message_get()` allocates and `LibSshSession` frees right after answering it, and the hash and fingerprint string are freed in the same function, while the `ssh_session`, the `ssh_channel`, the callback struct and the `StableRef` live until `LibSshSession.close()` frees them at the end of the connection. The diagram shows the usual order in one go, but the login really spreads over several `advance()` calls as the client's data arrives: when the key exchange answers `Pending` or no request is waiting, `Login` asks `isConnected` (`ssh_is_connected()`) to tell waiting from a lost connection, and whether the probe (`opt`) comes depends on the client. Not clear from the code: who frees the user name from `ssh_message_auth_user()` and the key from `ssh_message_auth_pubkey()`, since our code never does and assumes they belong to the `ssh_message`, copying the name into a Kotlin `String` before `ssh_message_free()`.

## Loop round

```mermaid
sequenceDiagram
    participant R as EventLoop (program)
    participant N as Connections (ssh module)
    participant C as Visit (program)
    participant K as LoggedInClient (ssh module)
    participant SS as ShutdownSignal (program)
    participant P as ActivityWatcher (ssh module)
    participant CH as LibSshChannel (ssh module)
    participant L as libssh (C)

    Note over R,P: before the loop, openSshServer() watches the listener and Main's wakeWhenReadable(ShutdownSignal.fd) the shutdown pipe
    P->>L: ssh_event_add_fd(event, fd, POLLIN, onReadable), once for each

    loop every round, until shutdown
        Note over R: timeout is 0 if work is waiting (a login with more work, a connection with input or events), otherwise LoopTiming.timeoutMs(): with the ScheduledTiming, the time until the earliest wake plus the slack, or no limit if none is scheduled
        R->>P: waitForActivity(timeout), through SshServer
        P->>L: ssh_event_dopoll(event, timeout)
        Note over P,L: returns when a watched fd is readable or the timeout ends. Watched: the shutdown pipe, the listener, the socket of each login, and each chatting session as a whole
        opt a chatting client got data, an EOF, a closed channel or room in its window
            L->>CH: onData / onEof / onClose / onWindowOpen (C callback, inside the poll)
            CH->>K: store(bytes) / handleInputEnd() / handleChannelEnd() / handleWindowOpen()
            K->>R: onActivity(), which adds the visit to visitsWithActivity
            Note over C,R: only stores and signals, nothing is sent from inside the poll. A window that opens signals only if output is waiting
        end
        Note over P,L: a readable fd that is only watched (the pipe, the listener, a login's socket) runs onReadable, which returns 0
        L-->>P: a status code, which the ActivityWatcher ignores
        P-->>R: returns

        R->>SS: tryConsumeShutdownRequest(), which is ShutdownSignal.tryConsumeRequest()
        Note over SS: reads the pipe, where the C signal handler writes a byte on SIGINT or SIGTERM
        SS-->>R: true / false
        opt true
            Note over R: leaves the loop, and VisitRegistry.shutDownAll() tells every person and closes every visit; Main's server.close() then closes the logins in progress
        end

        R->>R: LoopTiming.afterPoll(clock()): the ScheduledTiming forgets the wakes that have come, read before anyone looks at a deadline
        Note over N,L: a session libssh failed while polling gives no callback: the poll returned -1 and closed its socket
        R->>N: advanceLogins(), through SshServer: first signals each handed-over client whose connection has ended or whose quit has run out (signalIfEnded, which calls onActivity once), then accepts one waiting client if the program allows, and calls advance() on every login
        Note over R,N: a poll of the listener without waiting tells whether a client is waiting; what happens to a new session is in Connection sequence
        N-->>R: the clients whose login is done, and hasMoreLoginWork
        Note over R: each client becomes a user with a visit, through VisitRegistry.open(), unless the chat refuses its name
        R->>C: serveInputs(): processInput(), sendOutput(), then VisitRegistry.closeIfOver(), for each visit in visitsWithActivity
        R->>C: VisitRegistry.proposeDueLeaves(): the leave of each person whose lost connection's grace is over
        Note over R,C: during the round the room posts events to users (a join, a message, a departure), which adds them to usersWithEvents
        R->>C: serveEvents(): deliverEvents(), sendOutput(), then VisitRegistry.closeIfOver(), for the visit of each user in usersWithEvents
        Note over C,L: sendOutput() calls SshClient.send(), which first polls without waiting (ssh_event_dopoll with timeout 0) so that another connection's end is read before the write, and then writes; ssh_channel_write() can run the poll and the callbacks again, so work can be waiting at the next round
        opt LoopTiming.isCheckDue(): only the PollingTiming, every CHECK_INTERVAL (500 ms)
            R->>C: checkAllVisits(): sendOutput(), then VisitRegistry.closeIfOver(), for every visit
            Note over R,C: catches what nobody signalled: output that had no room, a connection that ended, a quit that ran out
        end
    end
```

The `EventLoop` sleeps in exactly one place, `SshServer.waitForActivity()`, which the `ActivityWatcher` carries out with libssh's `ssh_event_dopoll()`: it wakes when the shutdown pipe, the listener, a login's socket or a chatting session becomes readable, or when the timeout ends, which is 0 if work is already waiting, otherwise `WakeSchedule.untilNextWake()`: the time until the earliest scheduled wake plus the slack (`WAKE_SLACK`, 250 ms), rounded up to a whole millisecond, or -1, no limit, if nothing is scheduled. With the `ScheduledTiming` there is no periodic check: whatever the loop must act on either signals or has a time in the `WakeSchedule`. With the `PollingTiming` the loop never waits longer than `CHECK_INTERVAL`, and at the end of a round that has come after that long `checkAllVisits()` looks at every visit, as the loop did before the schedule; what libssh signals is used with both. For a chatting session libssh runs the C callbacks inside the poll, and they only store the bytes in the `LoggedInClient` and, through the program's `onActivity`, add its session to `visitsWithActivity`; `onWindowOpen` does the same when output was waiting for room. A connection libssh failed while polling gives no callback, so at the start of `advanceLogins` the `Connections` ask every handed-over client whether its connection has ended or its quit has run out (`signalIfEnded`), and each that has signals once. **The timing.** The loop reaches all of this through `LoopTiming` (`wakeAt`, `timeoutMs`, `afterPoll`, `isCheckDue`, `afterCheck`), so that how it is timed can be chosen without touching the loop: `ScheduledTiming`, described here, and `PollingTiming`, which has every visit checked at a fixed interval and ignores `wakeAt`. `Main` makes one with `timingFor(REACTOR_MODE)`; the constant is changed in the code, not by an argument. Of the `ScheduledTiming`, the `WakeSchedule` holds only times, which nothing else signals: a login's 60 s limit and a quit's 2 s grace (told by the `ssh` module through the `wakeAt` that `Main` gives `openSshServer`), and a lost connection's grace (told by `VisitRegistry`). It wakes the loop a slack after the earliest, never before it, and a time within the slack of one already kept is not kept, so ten times 3 ms apart are one wake and the list stays short whatever the clients do. It holds no actions: at each wake the owners look at their own deadlines (`Login.advance`, `LoggedInClient.signalIfEnded`, `VisitRegistry.proposeDueLeaves`), so a wake for nothing does no harm. The loop reads the clock once after the poll and has the schedule forget the wakes that have come (`dropPassed`) before any owner looks at a deadline, so that every owner, reading the clock later, sees what was forgotten as due; asking the clients is therefore in `advanceLogins`, not in the poll. After the poll the round always runs the same steps in the same order, whatever woke it, and each step finds its own work: the shutdown pipe first, then the logins (a new client and every login in progress, inside the server), the sessions with activity, the leaves that have fallen due, then the users with events. The pipe is the only part of the loop libssh doesn't own: the C signal handler writes a byte into it, and libssh's poll only notices that its read end is readable.

## What libssh tells of a lost connection

Measured with a throwaway probe (libssh 0.12.2; the patch is not kept): the log of `ssh_event_dopoll` (return code, time), an `ssh_event_add_fd` callback on each chatting client's own socket, the channel's EOF, close and `write_wontblock` callbacks, and the moment `hasEnded` turned true; against the real server binary, with a user chatting beside Alice. Times are to within 40 ms, the step of the test client's own waiting.

| What Alice's side does | What the program gets | When |
|---|---|---|
| Ctrl-D (channel EOF) | `onEof`, and the socket callback with `POLLIN` | at once, `ssh_event_dopoll` returns 0 |
| `shutdown` of the socket (FIN) | `ssh_event_dopoll` returns -1 once; no `onEof`, no `onClose`; no `POLLHUP` or `POLLRDHUP` to the socket callback | at once |
| reset (RST, `SO_LINGER` 0 and close) | the same as for FIN | at once |

- **The signal is the poll's return code,** not a callback: libssh's own poll of the session reads the end of the connection, fails the session and closes the socket, all inside `ssh_event_dopoll`, so a callback on the same fd sees only `POLLNVAL` (0x20) afterwards. A return of -1 doesn't say which session failed; `ssh_is_connected` of each tells.
- **How the program uses it:** the loop used to ignore the return code and notice 328 ms (FIN) and 327 ms (RST) later, when its 500 ms housekeeping came round (up to 500 ms). It now doesn't look at the code: each round, right after the poll, each handed-over client is asked once (`LoggedInClient.signalIfEnded`, one field read each), so the client is served in the round the poll returned, and the housekeeping is gone.
- **A second callback on a session's fd works** (it got `POLLIN` for data), but libssh closes the socket without removing it, and the leftover registration then reports `POLLNVAL` on every poll, about 5800 times in 0.3 s, until it is removed. Anything added for a session has to be removed with it.
- **`write_wontblock` does fire when a full window opens again:** it came with the size that fits (1 048 657 and 1 970 544 bytes in the window test, after the client read), and at the start of each channel with the whole window (2 097 152). The program now retries output that waited for room on this callback, not on a timer; the functional test `output beyond the window waits and arrives complete` fails without it.
- **Not measured:** a real OpenSSH client killed with `kill -9` (the kernel sends the same FIN or RST, so the first two rows are assumed to hold); a socket the kernel failed by keepalive or `TCP_USER_TIMEOUT` (needs a cut network; assumed to come through the same -1, not shown); what the return codes other than 0 and -1 mean (1 was returned during the `POLLNVAL` storm only).

- **A write fails an innocent session unless the ends are read first (found 2026-11-21, pinned in `SshChannelWriteTest`):** `ssh_channel_write` runs libssh's poll on the whole shared `ssh_event`. When another session's connection has ended and no `ssh_event_dopoll` has read that yet, the first session written to twice (a session no poll has covered since it joined the event: once) is failed by it: the write returns -1 and every later write and read of that session fails, while `ssh_is_connected` says connected, `ssh_get_error` is empty (`ssh_get_status` has `SSH_CLOSED_ERROR`) and the socket lives. The program took the -1 for a channel that failed and ended the visit as `Lost;...;no error`. `LoggedInClient.sendWhatFits` now calls `SshSession.pollWithoutWaiting()` (an `ssh_event_dopoll` with timeout 0, which reads the end and returns -1, and after which the writes succeed) before it writes. Not removed: the moment between that poll and the write, and what a write inside the poll's callbacks does. A session outside the event is not affected either, which is the other way out that was measured.
