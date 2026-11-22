# chat

The chat: its users, its room, and the rules for the whole chat. It knows nothing about SSH or terminals: people come in by their key and name, ask for things with commands, and get events. It is a deterministic state machine: `apply` is the one way to change it, so that several nodes applying the same commands in the same order get the same chat. Whoever runs it, the program in the root project, carries their lines in and shows them the events. For the one rule on what text may hold it uses the module `terminal` (`DisplayText`), and nothing else.

## What it offers

The contract is what the package `io.github.dandidev.sshc.chat` declares `public`; `explicitApi()` makes every declaration say whether it belongs to it. The files at the package root hold it:

| File | Part of the contract |
|---|---|
| `Chat.kt` | `Chat`: `apply` a command, and `userOrNull` to find a user by key. |
| `ChatCommand.kt` | `ChatCommand`: every change of the chat as data: `Join`, `Say`, `SayTo`, `GoToMain`, `GoToPrivate`, `LeaveRoom`, `DeleteRoom`, `ListRooms`, `ChangeNick`, `ChangeColor`, `LeaveChat`. What is random (a color) or names a join (`joinId`) comes in the command. |
| `RoomId.kt` | `RoomId`: a room's name, `Main` or `Private` by the two keys, the same in either order (`RoomId.between`). |
| `Conversation.kt` | `Conversation`: one private room as `/rooms` lists it (`ChatEvent.Rooms`). A private room closes when one of its two people leaves the chat (`ChatEvent.ConversationClosed`). |
| `CurrentRoom.kt` | `CurrentRoom`: the room a user is in, `Main` or `Private` with the other person's profile; `User.currentRoom`. |
| `User.kt` | `User`: one person in the chat, the same object wherever they are: `fingerprint`, `profile`, `takeEvents`. |
| `ChatEvents.kt` | `ChatEvent`: everything a user sees. `Profile` and `NickColor`: how a user appears. |
| `NickPolicy.kt` | `NickPolicy`: the rules for names; `cleanNick` drops control characters and invisible ones, so that two nicks cannot look the same. `isValidName`, `cleanNick` and `shortFingerprint` are public, as the program checks a name before it proposes a join, and its log and screen need the others. |

## How to use it

```kotlin
val chat = Chat(onEvents = { user -> usersWithEvents += user })   // only signals

if (!NickPolicy.isValidName(username)) refuse()                       // the chat would ignore such a join
chat.apply(ChatCommand.Join(fingerprint, username, joinId, color))      // welcomed, and the room heard it
val user = chat.userOrNull(fingerprint)

chat.apply(ChatCommand.Say(fingerprint, text))     // the chat knows no "/" commands
chat.apply(ChatCommand.SayTo(fingerprint, "bob", text)) // bob gets the line or a notice, the sender goes into the room, or hears "not here"
chat.apply(ChatCommand.GoToPrivate(fingerprint, "bob")) // the user's lines and events are those of that room now
chat.apply(ChatCommand.GoToMain(fingerprint))
chat.apply(ChatCommand.LeaveRoom(fingerprint, "bob"))   // the other is told; the room stays for them
chat.apply(ChatCommand.DeleteRoom(fingerprint, "bob"))  // the room is gone for both
chat.apply(ChatCommand.ListRooms(fingerprint))          // the user gets a ChatEvent.Rooms
chat.apply(ChatCommand.ChangeColor(fingerprint, name, randomColor))

show(user.takeEvents())                            // after onEvents
chat.apply(ChatCommand.LeaveChat(fingerprint, joinId)) // only this join's leave counts
```

- **One thread.** Every call comes from the same thread, the program's loop; nothing in here has locks.
- **Callbacks only signal.** `onEvents` runs inside any `apply` that changes the room, such as another user's `Say`: it must only note that this user has events.
- **The chat decides, the user holds.** A name and a color are the chat's rules for the whole chat; a user only holds them and its events. Limits such as how many messages someone may send are the program's.

## What it hides

In the package `io.github.dandidev.sshc.chat.internal`, which nothing outside the module can reach: a room, `Room`, who belongs to it, who is in it now and who gets what, for `#main` and for each private room of two, with its last 20 messages. Only those whose current room it is get what happens in it: a message goes to everyone but its sender; a join to everyone else; a departure and a change of nick to everyone.
