# chat

The chat: its users, its room, and the rules for the whole chat. It knows nothing about SSH or terminals: people come in by their key and name, ask for things with commands, and get events. Whoever runs it, the program in the root project, carries their lines in and shows them the events. For the one rule on what text may hold it uses the module `terminal` (`DisplayText`), and nothing else.

## What it offers

The contract is what the package `io.github.dandidev.sshc.chat` declares `public`; `explicitApi()` makes every declaration say whether it belongs to it. The files at the package root hold it:

| File | Part of the contract |
|---|---|
| `Chat.kt` | `Chat`: `join` lets a person in (`JoinResult`: joined as a user, or the name refused), `say`, `changeNick`, `changeColor`, `leave`. |
| `User.kt` | `User`: one person in the chat, the same object wherever they are: `fingerprint`, `profile`, `takeEvents`. |
| `ChatEvents.kt` | `ChatEvent`: everything a user sees. `Profile` and `NickColor`: how a user appears. |
| `Command.kt` | `Command` and `CommandParser`: what a line asks the chat for. `/width` and `/rlwrap` are the terminal's, not the chat's. |
| `NickPolicy.kt` | `NickPolicy`: the rules for names. `cleanNick` and `shortFingerprint` are public, as the program's log and screen need them. |

## How to use it

```kotlin
val chat = Chat(onEvents = { user -> usersWithEvents += user })   // only signals

when (val result = chat.join(fingerprint, username)) {
    JoinResult.NameRefused -> refuse()
    is JoinResult.Joined -> start(result.user)                         // welcomed, and the room heard it
}

when (val command = CommandParser.parse(line)) {
    is Command.Say -> chat.say(user, command.text)
    is Command.Nick -> chat.changeNick(user, command.name)
    is Command.Color -> chat.changeColor(user, command.name)
    // Quit, Help, Usage and Unknown are the caller's to act on
}

show(user.takeEvents())   // after onEvents
chat.leave(user)          // the room hears it, once
```

- **One thread.** Every call comes from the same thread, the program's loop; nothing in here has locks.
- **Callbacks only signal.** `onEvents` runs inside any call that changes the room, such as another user's `say`: it must only note that this user has events.
- **The chat decides, the user holds.** A name and a color are the chat's rules for the whole chat; a user only holds them and its events. Limits such as how many messages someone may send are the program's.

## What it hides

In the package `io.github.dandidev.sshc.chat.internal`, which nothing outside the module can reach: the room, `Room`, who is in it and who gets what. A message goes to everyone in it but its sender; a join to everyone else; a departure and a change of nick to everyone.
