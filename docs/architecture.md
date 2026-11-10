# Architecture

## Modules

```mermaid
flowchart LR
    subgraph root["root project: the program"]
        Main
        EventLoop
        Sessions
        ClientSession
        Protections["FloodGuard, Admission"]
        ChatView
        ServerEvents
    end
    subgraph chatApi["module chat: contract"]
        Chat
        Member
        CommandParser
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
        Logins["Logins<br/>runs each Login"]
        LoggedInClient["LoggedInClient<br/>input, output, quit"]
        SshSession
        SshChannel
        LibSshServer["LibSshServer<br/>SshListener owns the ssh_bind<br/>ActivityWatcher owns the ssh_event"]
        LibSshSession["LibSshSession<br/>owns the ssh_session and the ssh_message"]
        LibSshChannel["LibSshChannel<br/>owns the ssh_channel and its callbacks"]
    end
    Main --> EventLoop
    Main -->|openSshServer| SshServer
    EventLoop --> Sessions
    EventLoop --> SshServer
    Sessions --> Chat
    Sessions --> ClientSession
    ClientSession --> SshClient
    ClientSession --> Terminal
    ClientSession --> Member
    ClientSession --> CommandParser
    ClientSession --> Protections
    ClientSession --> ChatView
    Chat --> Room
    Room --> Member
    ServerEvents -.->|implements| SshServerEvents
    LoggedInClient -.->|implements| SshClient
    Logins --> LoggedInClient
    LoggedInClient --> SshSession
    LoggedInClient --> SshChannel
    LibSshServer -.->|implements| SshServer
    LibSshServer --> Logins
    Logins --> SshServerEvents
    Logins --> SshSession
    LibSshSession -.->|implements| SshSession
    LibSshChannel -.->|implements| SshChannel
```

Three modules and the program. `chat` is everything chat: its members, room and commands; it knows nothing about SSH or terminals. `terminal` is one person's screen and keyboard. `ssh` is everything SSH, starting with the Kotlin binding of libssh. The root project is the program that joins them: `Main` builds the server with `openSshServer()` and the `EventLoop`, and the loop lets each client whose login is done into the chat, through `Sessions`, as a `ClientSession` that joins its connection to a terminal and a member. The root's functional, screen and load tests test the binary that results.

Each module shows only its contract, described in its README, and keeps everything else in its `internal` package. In [chat/README.md](../chat/README.md), `Chat` lets people in as members. In [terminal/README.md](../terminal/README.md), a `Terminal` turns bytes into lines and shows text above the typed line. In [ssh/README.md](../ssh/README.md), the server runs the logins and hands over clients that have logged in. The `ssh` API has three groups, each for one thing with its own life: `SshServer` waits, accepts clients and runs their logins for as long as the server runs, and asks the program, through `SshServerEvents`, who may connect and tells it what its log needs; `SshClient` is a client that has logged in, until it's closed; and `SshChannel` carries that client's bytes. Inside, `Logins` runs each login as a `Login` over the client's `SshSession`. Each internal class owns its libssh handles and frees them in order; nothing else in the API is public, so the compiler keeps the root from the internals, and `checkLibsshBoundary` keeps it from calling libssh directly. The diagrams below show the `ssh` boundary at work, call by call.

## Connection sequence

```mermaid
sequenceDiagram
    participant R as EventLoop (program)
    participant N as Logins (ssh module)
    participant G as Login (ssh module)
    participant C as ClientSession (program)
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
    Note over N,A: Logins asks SshServerEvents.mayConnect() with the connections it counts, and if the program refuses, LibSshSession.close() frees the session at once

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
    Note over R: Sessions.open() asks Chat.join(): a refused name is told why and closed with exit status 1

    R->>C: ClientSession(client, member, ...), with a new Terminal
    R->>K: listen(onInput), which signals at once if input is already waiting
    Note over CH,L: still allocated: ssh_session, ssh_channel, the callback struct and the StableRef. LibSshSession.close() frees them: ssh_event_remove_session, ssh_channel_close, ssh_channel_free, the callback struct, the StableRef, ssh_disconnect, ssh_free
```

`Logins` starts a login: `SshListener.acceptOrNull()` allocates the `ssh_session` handle with `ssh_new()` and hands it to `LibSshSession`, and from then on `Login` and, once the login is done, the `LoggedInClient` reach libssh only through `LibSshSession` and `LibSshChannel`, getting only Kotlin values back (`Done`, `Pending` or `Failed`, a `SshRequest`, a `LibSshChannel`, a `ByteArray`). Each client request is an `ssh_message` that `ssh_message_get()` allocates and `LibSshSession` frees right after answering it, and the hash and fingerprint string are freed in the same function, while the `ssh_session`, the `ssh_channel`, the callback struct and the `StableRef` live until `LibSshSession.close()` frees them at the end of the connection. The diagram shows the usual order in one go, but the login really spreads over several `advance()` calls as the client's data arrives: when the key exchange answers `Pending` or no request is waiting, `Login` asks `isConnected` (`ssh_is_connected()`) to tell waiting from a lost connection, and whether the probe (`opt`) comes depends on the client. Not clear from the code: who frees the user name from `ssh_message_auth_user()` and the key from `ssh_message_auth_pubkey()`, since our code never does and assumes they belong to the `ssh_message`, copying the name into a Kotlin `String` before `ssh_message_free()`.

## Loop round

```mermaid
sequenceDiagram
    participant R as EventLoop (program)
    participant N as Logins (ssh module)
    participant C as ClientSession (program)
    participant K as LoggedInClient (ssh module)
    participant SS as ShutdownSignal (program)
    participant P as ActivityWatcher (ssh module)
    participant CH as LibSshChannel (ssh module)
    participant L as libssh (C)

    Note over R,P: before the loop, openSshServer() watches the listener and Main's wakeWhenReadable(ShutdownSignal.fd) the shutdown pipe
    P->>L: ssh_event_add_fd(event, fd, POLLIN, onReadable), once for each

    loop every round, until shutdown
        Note over R: timeout is 0 if work is waiting (a login with more work, a connection with input or events), otherwise the time left until housekeeping, at most 500 ms
        R->>P: waitForActivity(timeout), through SshServer
        P->>L: ssh_event_dopoll(event, timeout)
        Note over P,L: returns when a watched fd is readable or the timeout ends. Watched: the shutdown pipe, the listener, the socket of each login, and each chatting session as a whole
        opt a chatting session got data, an EOF or a closed channel
            L->>CH: onData / onEof / onClose (C callback, inside the poll)
            CH->>K: store(bytes) / handleInputEnd() / handleChannelEnd()
            K->>R: onInput(), which adds the session to sessionsWithInput
            Note over C,R: only stores and signals, nothing is sent from inside the poll
        end
        Note over P,L: a readable fd that is only watched (the pipe, the listener, a login's socket) runs onReadable, which returns 0
        L-->>P: a status code, which the ActivityWatcher ignores
        P-->>R: returns

        R->>SS: tryConsumeShutdownRequest(), which is ShutdownSignal.tryConsumeRequest()
        Note over SS: reads the pipe, where the C signal handler writes a byte on SIGINT or SIGTERM
        SS-->>R: true / false
        opt true
            Note over R: leaves the loop, and Sessions.shutDownAll() tells every person and closes every session; Main's server.close() then closes the logins in progress
        end

        R->>N: advanceLogins(), through SshServer: accepts one waiting client if the program allows, and calls advance() on every login
        Note over R,N: a poll of the listener without waiting tells whether a client is waiting; what happens to a new session is in Connection sequence
        N-->>R: the clients whose login is done, and hasMoreLoginWork
        Note over R: each client becomes a member with a session, through Sessions.open(), unless the chat refuses its name
        R->>C: serveInputs(): processInput(), sendOutput(), then Sessions.closeIfOver(), for each session in sessionsWithInput
        Note over R,C: during the round the room posts events to members (a join, a message, a departure), which adds them to membersWithEvents
        R->>C: serveEvents(): deliverEvents(), sendOutput() for the session of each member in membersWithEvents
        Note over C,L: sendOutput() calls SshClient.send(), whose ssh_channel_write() can run the poll and the callbacks again, so work can be waiting at the next round
        opt 500 ms have passed since the last housekeeping
            R->>C: doHousekeeping(): sendOutput(), then Sessions.closeIfOver(), for every session
            Note over R,C: catches what gives no signal: a dropped socket, a deadline, output that had no room
        end
    end
```

The `EventLoop` sleeps in exactly one place, `SshServer.waitForActivity()`, which the `ActivityWatcher` carries out with libssh's `ssh_event_dopoll()`: it wakes when the shutdown pipe, the listener, a login's socket or a chatting session becomes readable, or when the timeout ends, which is 0 if work is already waiting and at most 500 ms otherwise. For a chatting session libssh runs the C callbacks inside the poll, and they only store the bytes in the `LoggedInClient` and, through the program's `onInput`, add its session to `sessionsWithInput`. After the poll the round always runs the same steps in the same order, whatever woke it, and each step finds its own work: the shutdown pipe first, then the logins (a new client and every login in progress, inside the server), the sessions with input, then the members with events, and the housekeeping when it's due. The pipe is the only part of the loop libssh doesn't own: the C signal handler writes a byte into it, and libssh's poll only notices that its read end is readable.
