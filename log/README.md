# log

The log of the process. It knows nothing about what it is told, and depends on `terminal` only for `DisplayText`.

## Contract

| Name | Is |
|---|---|
| `Log.info`, `Log.error` | queue a line; `error` also takes a `cause` |
| `quoted` | makes a value a client chose harmless, between quotes |
| `LogOutput` | `start` (once) and `stop` the log thread; `takeQueued` for tests |

A line is `time level address fingerprint nick event message`, with `-` for what isn't known:

```
2026-11-25T20:00:00Z INFO 203.0.113.7:50412 SHA256:abc 'bob' leave quit
```

- The event is a value of the caller's own `enum`, written in lower case.
- `error` is only a failure of the server itself; all that happens to a client is `info`.
- Whatever a client chose goes through `quoted`; the nick column is quoted by `Log`.
- An exception follows its line with its stack trace, unchanged.
- Any thread may log, and none waits. The queue holds 1024 lines and drops the oldest.
