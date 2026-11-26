# chat

The users, the room `#main` and the rules for names and colors. It knows nothing about SSH or terminals, and uses `terminal` only for `DisplayText`. It is deterministic: commands are the only way to change it, so several nodes applying the same commands get the same chat.

## API

[`ChatApi.kt`](src/nativeMain/kotlin/ChatApi.kt) is the only public file. A user is named by the fingerprint of their key.

| Call | Does |
|---|---|
| `ChatApi.apply(command)` | `Join`, `Say`, `ChangeNick`, `ChangeColor` or `LeaveChat`; returns an `Admission`, a `Renaming`, `Applied` or `NotInChat` |
| `ChatApi.takeEvents()` | the waiting `ChatEvent`s by fingerprint; nothing for someone who left |
| `ChatApi.profileOrNull(fingerprint)` | nick and color, or `null` if not in the chat |

Also public: `Profile`, `NickColor` and `NickPolicy` (the one rule for names).

- A join is refused, in this order: the name is no nick, the key is in already, the nick is taken.
- The chat never calls back and logs nothing. One thread calls it.
- Whatever is random comes in the command.

## Inside

`ChatApi` passes every call to `Chat` (`internal open`), which holds the `User`s and the `Room`. The room keeps its last 20 messages; a message goes to everyone but its sender, a join to everyone else, a leave and a rename to everyone.
