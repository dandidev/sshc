# log

The log of the process. Any module calls it where there is something to tell; it knows nothing about what it is told. It depends on the module `terminal` only, for the rule of what may be shown.

## What it offers

The contract is what the package `io.github.dandidev.sshc.log` declares `public`; `explicitApi()` makes every declaration say whether it belongs to it.

| File | Part of the contract |
|---|---|
| `Log.kt` | `Log`: `info` and `error` queue a line from its columns. This is all that code with something to tell calls, besides `quoted`. |
| `Quoting.kt` | `quoted`: makes a value that a client chose harmless, between quotes. |
| `LogOutput.kt` | `LogOutput`: `start` (once) and `stop` the log thread, for whoever runs the process; `takeQueued` for tests. |

## How to use it

```kotlin
Log.info(ProgramLogEvent.LEAVE, "quit", address = clientAddress, fingerprint = fingerprint, nick = nick)
Log.error(SshLogEvent.ACCEPT, reason)
Log.error(ProgramLogEvent.CRASH, "unhandled exception", cause = exception)

// whoever runs the process
LogOutput.start()                       // the log thread writes the lines from now on
LogOutput.stop()                        // writes what is left, waiting at most a second; then the process ends
```

A line is `time level address fingerprint nick event message`, one space between them:

```
2026-11-25T20:00:00Z INFO 203.0.113.7:50412 SHA256:abc 'bob' leave quit
```

- **A column the caller doesn't know** is `-`.
- **The event** is a value of an `enum` of the caller's own, written as its name in lower case; `:log` knows none of them.
- **An exception** goes to `error` as its last parameter, `cause`: its stack trace and causes follow the line on lines of their own, as they are, with nothing added or taken out.
- **`info` or `error`:** `error` is a failure of the server itself, which whoever runs it has to act on. All that happens to a client is `info`, a refusal or a drop too, so that a client can't fill the log with errors.
- **Whatever a client chose goes through `quoted`,** so that it can't pass for the words around it; the nick column is quoted by `Log` itself. The line, though not an exception after it, loses what could start another line or act on a terminal, whether or not it was quoted.
- **Any thread** may call `info` and `error`, and neither waits. Lines logged before `start` are kept in the queue.

## What it hides

In the package `io.github.dandidev.sshc.log.internal`:

- the log thread, named `log`, and the queue between the callers and it, which holds 1024 lines and drops the oldest when full (`LogQueue`);
- how a value is escaped: what doesn't show, what isn't UTF-8, the quote and the backslash become `\\xNN`, byte by byte (`Escaping.kt`).
