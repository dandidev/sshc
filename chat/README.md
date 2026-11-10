# chat

The chat: its room, the users in it, their commands, and how all of it looks in a terminal. It knows nothing about SSH or sockets and depends on no other module: it gets the bytes a user typed and gives back the text to show them. Whoever runs it, the program in the root project, decides when that happens and how the bytes travel.

## What it offers

The contract is what the package `io.github.dandidev.sshc.chat` declares `public`; `explicitApi()` makes every declaration say whether it belongs to it. The files at the package root hold it:

| File | Part of the contract |
|---|---|
| `Chat.kt` | `Chat`: the chat itself, and the way into it. `newSession` gives one `ChatSession` per user. |
| `ChatSession.kt` | `ChatSession`: one user's part in the chat. `join` and `leave` the room, `receive` the bytes they typed, `handleInputEnd` when they won't type more, `deliver` what happened to them; `isQuitRequested` and `isFlooding` tell the caller when to end. `HELP_TEXT` and `MAX_REFUSED_IN_A_ROW`, for tests that measure against them. |
| `Sanitize.kt` | The rules for untrusted names and text: `isDisplayable`, `isValidName`, `cleanNick`. The program needs them for a login and for its log. |
| `TerminalText.kt` | `CRLF`, the line end for any text the program sends a user besides the chat's own. |

## How to use it

```kotlin
val chat = Chat()

// One per user, once they have logged in.
val session = chat.newSession(
    fingerprint, nick,
    enqueueOutput = output::enqueue,                 // only queues: sending is the caller's
    onEvents = { connectionsWithEvents += connection }, // only signals: deliver later
    tryTakeMessage = { messageTokens.tryTake(clock()) },
)
session.join()                 // after what onEvents needs is set up

session.receive(bytes)         // what the user typed, as it arrives
session.deliver()              // after onEvents: shows the user what happened
session.handleInputEnd()       // the user's EOF, which counts as a quit

if (session.isQuitRequested || session.isFlooding) session.leave()
```

- **One thread.** Every call comes from the same thread, the program's reactor; nothing in here has locks.
- **Callbacks only store and signal.** `onEvents` can run during any call that changes the room, such as another user's `join` or `receive`: it must only note that this user has events, which `deliver` shows later.
- **Output is only queued.** The chat hands its text to `enqueueOutput` and never waits for it to be sent.
- **The caller sets the rate.** `tryTakeMessage` is asked once for each line that would reach the room; the chat decides which lines those are and when refused ones in a row make the user flooding, and tells the user itself.

## What it hides

In the package `io.github.dandidev.sshc.chat.internal`, which nothing outside the module can reach:

- the room: who is in it, unique nicks, colors, and which user gets which event (`Room`, `ChatEvents.kt`);
- the commands and how a line is read: whole lines out of any bytes, terminal answers, broken UTF-8 (`Input.kt`, `LineReader`, `Utf8Decoder`);
- how everything looks: ANSI colors, the prompt, wrapping to the user's width, putting messages above the line being typed, and the rlwrap mode (`Render.kt`).
