# chat

The chat: its members, its room, and the rules for the whole chat. It knows nothing about SSH or terminals: people come in by their key and name, ask for things with commands, and get events. Whoever runs it, the program in the root project, carries their lines in and shows them the events. For the one rule on what text may hold it uses the module `terminal` (`DisplayText`), and nothing else.

## What it offers

The contract is what the package `io.github.dandidev.sshc.chat` declares `public`; `explicitApi()` makes every declaration say whether it belongs to it. The files at the package root hold it:

| File | Part of the contract |
|---|---|
| `Chat.kt` | `Chat`: `join` lets a person in (`JoinResult`: joined as a member, or the name refused), `say`, `changeNick`, `changeColor`, `leave`. |
| `Member.kt` | `Member`: one person in the chat, the same object wherever they are: `fingerprint`, `profile`, `takeEvents`. |
| `ChatEvents.kt` | `ChatEvent`: everything a member sees. `Profile` and `NickColor`: how a member appears. |
| `Command.kt` | `Command` and `CommandParser`: what a line asks the chat for. `/width` and `/rlwrap` are the terminal's, not the chat's. |
| `NickPolicy.kt` | `NickPolicy`: the rules for names. `cleanNick` and `shortFingerprint` are public, as the program's log and screen need them. |

## How to use it

```kotlin
val chat = Chat(onEvents = { member -> membersWithEvents += member })   // only signals

when (val result = chat.join(fingerprint, username)) {
    JoinResult.NameRefused -> refuse()
    is JoinResult.Joined -> start(result.member)                         // welcomed, and the room heard it
}

when (val command = CommandParser.parse(line)) {
    is Command.Say -> chat.say(member, command.text)
    is Command.Nick -> chat.changeNick(member, command.name)
    is Command.Color -> chat.changeColor(member, command.name)
    // Quit, Help, Usage and Unknown are the caller's to act on
}

show(member.takeEvents())   // after onEvents
chat.leave(member)          // the room hears it, once
```

- **One thread.** Every call comes from the same thread, the program's loop; nothing in here has locks.
- **Callbacks only signal.** `onEvents` runs inside any call that changes the room, such as another member's `say`: it must only note that this member has events.
- **The chat decides, the member holds.** A name and a color are the chat's rules for the whole chat; a member only holds them and its events. Limits such as how many messages someone may send are the program's.

## What it hides

In the package `io.github.dandidev.sshc.chat.internal`, which nothing outside the module can reach: the room, `Room`, who is in it and who gets what. A message goes to everyone in it but its sender; a join to everyone else; a departure and a change of nick to everyone.
