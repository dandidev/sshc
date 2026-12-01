# chat

Users, the room and the rules for names and colors, deterministic and without SSH or terminals. The API is [`ChatApi.kt`](src/nativeMain/kotlin/ChatApi.kt), documented there: the interface `Chat`, its factory and the data that crosses. Whoever sends a command learns what became of it from what `apply` returns; events are what happened in the room, for each user.
