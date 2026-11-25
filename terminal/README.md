# terminal

One person's screen and keyboard, for as long as one connection lasts. It knows nothing about the chat or SSH and depends on no other module: bytes come in and finished lines go out; text goes in and is shown the way a terminal in line mode needs it.

## What it offers

The contract is what the package `io.github.dandidev.sshc.terminal` declares `public`; `explicitApi()` makes every declaration say whether it belongs to it. The files at the package root hold it:

| File | Part of the contract |
|---|---|
| `Terminal.kt` | `Terminal`: `read` the bytes a client sent into lines, `askWidth`, `trySetWidth`, `turnRlwrapOn` and `turnRlwrapOff` for the screen's settings, `showPrompt` after each Enter, and `show`, the one way other text reaches the screen. `TypedLines`: what one read gave. |
| `Placement.kt` | `Placement`: where `show` puts its lines: `Reply` right after Enter, `Meanwhile` while the user may be typing (with the prompt that may follow), `Last` for the connection's last lines. |
| `StyledText.kt` | `StyledText`, `Span` and `TextColor`: a line with colors but without terminal codes. |
| `DisplayText.kt` | `DisplayText.isDisplayable`: the one rule for what may reach a terminal or the log. `DisplayText.isVisible`: the one rule for whether a whole text shows, by code point, which the nick and the log use. |

## How to use it

```kotlin
val terminal = Terminal(output = { text -> connection.queue(text.encodeToByteArray()) })

val typed = terminal.read(bytes)
for (line in typed.lines) {
    handle(line)                                         // the terminal knows no "/" commands
}
if (typed.hasLineEnd) terminal.showPrompt(prompt)        // the line is empty only right after Enter

terminal.show(replies, Placement.Reply)                  // right after Enter, before the prompt
terminal.show(lines, Placement.Meanwhile(prompt))        // text that happened meanwhile
terminal.show(goodbye, Placement.Last)                   // nothing follows
```

- **One thread.** Every call comes from the same thread, the program's reactor.
- **It only queues.** Its text goes to `output`, which must only queue it: sending is the caller's.
- **It never redraws the typed line.** The client's terminal holds that line in line mode; the terminal writes above it, or, with rlwrap on, clears it and writes a new prompt, as `rlwrap` holds the line.

## What it hides

In the package `io.github.dandidev.sshc.terminal.internal`:

- how bytes become lines: broken UTF-8, terminal escape sequences, the terminal's answers, at most 1024 characters a line (`LineReader`, `Utf8Decoder`, `EscapeFilter`);
- the codes and the layout: colors, clearing the line, asking the terminal for its width, wrapping to the width, and writing above the typed line (`ScreenText.kt`);
- the width, 80 columns until set, between 1 and 10000, and the rlwrap mode.
