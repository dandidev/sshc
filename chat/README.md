# chat

Users, the room and the rules for names and colors, deterministic and without SSH or terminals. The API is [`ChatApi.kt`](src/nativeMain/kotlin/ChatApi.kt), documented there: the interface `Chat`, its factory and the data that crosses. One way in and one way out: `apply` takes a command and returns nothing, and `takeEvents` gives, for each `Presence`, everything that came of it, an answer to whoever asked included (`Welcome`, `JoinRefused`, `NickRefused`, `ColorChanged`) and what happened in the room.
