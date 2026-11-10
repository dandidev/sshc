# chat

The chat: its room, the users in it, their commands, and how all of it looks in a terminal. It knows nothing about SSH or sockets and depends on no other module. A person is one `User`, from the moment they're let in until they leave: the room holds that very user, and so does whoever runs the chat. What the chat needs from the outside, a user's connection, it says in its contract, and the program gives it.

## What it offers

The contract is what the package `io.github.dandidev.sshc.chat` declares `public`; `explicitApi()` makes every declaration say whether it belongs to it. The files at the package root hold it:

| File | Part of the contract |
|---|---|
| `Chat.kt` | `Chat`: the chat itself, and the way in. `join` lets a person in over their connection and returns them as a `User`. |
| `User.kt` | `User`: one person in the chat. `processInput`, `deliver`, `sendOutput`, `refresh`, `close` and `shutDown`; `hasLeft` and `leaveReason` say when and why they go. `HELP_TEXT` and `MAX_REFUSED_IN_A_ROW`, for tests that measure against them. |
| `Connection.kt` | `Connection`: what a user needs from their connection, which the program gives. `Received`: what came over it. |
| `LeaveReason.kt` | `LeaveReason`: why a user left. |
| `Sanitize.kt` | `isDisplayable` and `cleanNick`, the rules for untrusted text and names, which the program needs for its log. |

## How to use it

```kotlin
val chat = Chat()

// One per person who logged in.
val user = chat.join(
    username, fingerprint, connection,
    tryTakeMessage = { messageTokens.tryTake(clock()) },
    onEvents = usersWithEvents::add,        // only signals: deliver later
)
if (user.hasLeft) { log(user.leaveReason); user.close() }   // a refused name

user.processInput()    // after the connection signalled input
user.deliver()         // after onEvents: shows the user what happened
user.sendOutput()      // after either, outside the handling of input
user.refresh()         // now and then: a lost connection gives no other sign
if (user.hasLeft) { log(user.leaveReason); user.close() }

user.shutDown()        // when the server stops
```

- **One thread.** Every call comes from the same thread, the program's reactor; nothing in here has locks.
- **Callbacks only signal.** `onEvents` can run during any call that changes the room, such as another user's `processInput`: it must only note that this user has events, which `deliver` shows later.
- **The user sends only when asked.** It queues its text on its connection, and `sendOutput` has the connection send it.
- **The caller sets the rate.** `tryTakeMessage` is asked once for each line that would reach the room; the user decides which lines those are, and when refused ones in a row make them flooding.
- **The user says why it left.** A quit, a lost connection, a refused name, flooding, too much input or not reading: the caller logs it and closes the user. The user has told the person already, where there was something to tell.

## What it hides

In the package `io.github.dandidev.sshc.chat.internal`, which nothing outside the module can reach:

- the room: who is in it, unique nicks, colors, and which user gets which event (`Room`, `ChatEvents.kt`);
- the commands and how a line is read: whole lines out of any bytes, terminal answers, broken UTF-8 (`Input.kt`, `LineReader`, `Utf8Decoder`);
- how everything looks: ANSI colors, the prompt, wrapping to the user's width, putting messages above the line being typed, and the rlwrap mode (`Render.kt`);
- the name check: a name that holds what a terminal could act on is refused, with exit status 1.
