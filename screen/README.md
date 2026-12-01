# screen

Everything one person sees and types: bytes in, lines out, and the words and colors for what happens in the chat, shown on their terminal. The API is [`ScreenApi.kt`](src/nativeMain/kotlin/ScreenApi.kt), documented there: the class `Screen` and the messages it is told. How a terminal works is the module `terminal`'s, which only this module uses.
