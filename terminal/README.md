# terminal

One person's screen and keyboard for one connection. Bytes come in and whole lines go out; text goes in and appears above the line being typed. It depends on no other module.

## Contract

Public in the package root; the rest is in `internal`.

| Name | Is |
|---|---|
| `Terminal` | `read`, `askWidth`, `trySetWidth`, `turnRlwrapOn`/`Off`, `showPrompt`, `show` |
| `Placement` | where `show` puts lines: `Reply`, `Meanwhile(prompt)`, `Last` |
| `StyledText`, `Span`, `TextColor` | colored text without terminal codes |
| `DisplayText` | the one rule for what may reach a screen or the log (`isDisplayable`, `isVisible`) |

```kotlin
val terminal = Terminal(output = { text -> SshApi.send(clientId, text.encodeToByteArray()) })
val typed = terminal.read(bytes)
for (line in typed.lines) handle(line)
if (typed.hasLineEnd) terminal.showPrompt(prompt)
terminal.show(lines, Placement.Meanwhile(prompt))
```

- It only hands text to `output`; sending is the caller's.
- It never redraws the typed line, which the client's terminal holds (except with `/rlwrap on`).
- Lines are at most 1024 characters; the width is 80 until set (1–10 000).
