# chat

The chat: its users, its room, and the rules for the whole chat. It knows nothing about SSH or terminals: people come in by their key and name, ask for things with commands, and get events. It is a deterministic state machine: `apply` is the one way to change it, so that several nodes applying the same commands in the same order get the same chat. Whoever runs it, the program in the root project, carries their lines in and shows them the events. For the one rule on what text may hold it uses the module `terminal` (`DisplayText`), and nothing else.

## What it offers

The contract is what the package `io.github.dandidev.sshc.chat` declares `public`; `explicitApi()` makes every declaration say whether it belongs to it. The files at the package root hold it:

| File | Part of the contract |
|---|---|
| `Chat.kt` | `Chat`: `apply` a command, which answers what became of it, and `userOrNull` to find a user by key. |
| `CommandOutcome.kt` | `CommandOutcome`: what `apply` answers: an `Admission`, a `Renaming`, `Applied` or `NotInChat`. |
| `Renaming.kt` | `Renaming`: what the chat made of a wish for another nick: `Renamed(oldNick, newNick)`, `NickTaken`, `NickNotAllowed` or `Unchanged`, each with the nick the person had. |
| `ChatCommand.kt` | `ChatCommand`: every change of the chat as data: `Join`, `Say`, `ChangeNick`, `ChangeColor`, `LeaveChat`. What is random comes in the command, and a color comes as a `NickColor`, never as a word. |
| `Admission.kt` | `Admission`: what the chat made of a person who asked to come in: `Admitted(nick)`, `NickNotAllowed`, `AlreadyIn` or `NickTaken(nick)`. |
| `User.kt` | `User`: one person in the chat, the same object wherever they are: `fingerprint`, `profile`, `takeEvents`. |
| `ChatEvents.kt` | `ChatEvent`: everything a user sees. `Profile` and `NickColor`: how a user appears. |
| `NickPolicy.kt` | `NickPolicy`: the one rule for names, `isAllowed`: a name is a nick as it is, or it is refused, at login and at `/nick` alike; only characters that show, by the rule of `DisplayText`, at most `MAX_NICK_LENGTH`. `MAX_NICK_LENGTH` and `shortFingerprint` are public, as the program's screen needs them; whether a name may join is the chat's own decision. |

## How to use it

```kotlin
val chat = Chat(onEvents = { user -> usersWithEvents += user })   // only signals

when (val admission = chat.apply(ChatCommand.Join(fingerprint, wantedNick, color))) { // the chat alone decides who comes in
    is Admission.Admitted -> {}   // welcomed, and the room heard it: chat.userOrNull(fingerprint) has the user
    Admission.NickNotAllowed, Admission.AlreadyIn, is Admission.NickTaken -> refuse(admission)
    else -> error("a join is answered with an admission")
}

chat.apply(ChatCommand.Say(fingerprint, text))     // the chat knows no "/" commands
chat.apply(ChatCommand.ChangeColor(fingerprint, NickColor.namedOrNull(word) ?: randomColor))  // the word is the caller's

show(user.takeEvents())                            // after onEvents
chat.apply(ChatCommand.LeaveChat(fingerprint))
```

- **One thread.** Every call comes from the same thread, the program's loop; nothing in here has locks.
- **Callbacks only signal.** `onEvents` runs inside any `apply` that changes the room, such as another user's `Say`: it must only note that this user has events.
- **The answer comes with the decision.** `apply` returns it at once, with what was true then, so whoever asked never has to read it out of events, which are for showing. The chat logs nothing itself: it will run on every node, and a node's log is that node's.
- **The chat decides, the user holds.** A name and a color are the chat's rules for the whole chat; a user only holds them and its events. Limits such as how many messages someone may send are the program's.

## What it hides

In the package `io.github.dandidev.sshc.chat.internal`, which nothing outside the module can reach: the room, `Room`: who is in it and who gets what, with its last 20 messages, which it shows to whoever joins. A message goes to everyone but its sender; a join to everyone else; a departure and a change of nick to everyone.
