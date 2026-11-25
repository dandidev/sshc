# log

The log of the process. Any module calls it where there is something to tell; it knows nothing about what it is told. It depends on the module `terminal` only, for the rule of what may be shown.

## What it offers

The contract is what the package `io.github.dandidev.sshc.log` declares `public`; `explicitApi()` makes every declaration say whether it belongs to it.

| File | Part of the contract |
|---|---|
| `Log.kt` | `Log`: `info` and `error` queue a line; `quoted` makes a value that a client chose harmless, between quotes; `drain` and `close` for whoever runs the log thread; `takeQueued` for tests. |

## How to use it

```kotlin
Log.info("Nickname ${Log.quoted(oldNick)} $fingerprint changed to ${Log.quoted(newNick)}")
Log.error("Accept error: $reason")

// on the log thread, until close
Log.drain()
```

A line is `time level text`, such as `2026-11-25T20:00:00Z INFO Server stopped.`

- **`info` or `error`:** `error` is a failure of the server itself, which whoever runs it has to act on. All that happens to a client is `info`, a refusal or a drop too, so that a client can't fill the log with errors.
- **Whatever a client chose goes through `quoted`,** so that it can't pass for the words around it. The whole text loses what could start another line or act on a terminal, whether or not it was quoted.
- **Any thread** may call `info` and `error`, and neither waits.

## What it hides

In the package `io.github.dandidev.sshc.log.internal`:

- the queue between the callers and the log thread, which holds 1024 lines and drops the oldest when full (`LogQueue`);
- how a value is escaped: what doesn't show, what isn't UTF-8, the quote and the backslash become `\\xNN`, byte by byte (`Escaping.kt`).
