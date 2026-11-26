# ssh

Everything SSH, and the only module that sees libssh. It accepts clients, runs their logins with the rules a public server needs, and reports what logged-in clients do. It knows nothing about the chat. It logs the logins and what it can't do itself.

## API

[`SshApi.kt`](src/nativeMain/kotlin/SshApi.kt) is the only public file. Everything else is `internal`.

| Call | Does |
|---|---|
| `SshApi.start(port, hostkey, maxConnections, wakeFd, clock)` | starts listening; `false` if it can't, with the reason logged |
| `SshApi.awaitEvents(timeout)` | sends waiting output, waits, and returns what happened |
| `SshApi.send(clientId, bytes)` | queues output; the next `awaitEvents` sends it |
| `SshApi.closeGracefully(clientId, exitStatus)` | ends the connection the way the client expects; `Ended` follows |
| `SshApi.closeNow(clientId, exitStatus)` | frees the connection |
| `SshApi.stop()` | closes the logins in progress and stops listening; close every client first |

| Event | Carries |
|---|---|
| `LoggedIn` | `Client`: `id`, `address`, `username` (raw, untrusted), `keyFingerprint` |
| `Received` | `clientId`, `chunks`, `isEndOfInput` |
| `Overflowed` | `clientId`, `buffer` (`INPUT` or `OUTPUT`) |
| `Ended` | `clientId`, `error` (libssh's, may repeat what the client sent) |

- For one client `LoggedIn` comes first; each overflow and the end are reported once.
- A call naming a closed or unknown client does nothing.
- One thread makes the calls, except that `start` may come from another before it begins, and `stop` from another once it has stopped. Start the log first.

## Inside

```
SshApi (object)
  └─ LibSshServer      connection limit, the wait, joins the two below
       ├─ LoginHandler    logins in progress (PendingLogin)
       └─ ClientHandler   logged-in clients by id (LibSshConnection)
```

`SshAcceptor` (`ssh_bind`), `Poller` (`ssh_event`), `LibSshSession` and `LibSshChannel` own the libssh handles. `LibSshServer` is `open`: a test replaces it, or brings its own sessions to it. The libssh behaviour the design relies on: [architecture.md](../docs/architecture.md).
