# terminal

One person's screen and keyboard: bytes in, lines out, text shown above the typed line, which it never redraws (except with `/rlwrap on`). It writes the prompt itself, when one is due, and knows none of the words a person reads: its user gives the prompt and the lines that report a width. What may be shown is the rule of `text`. The API is [`TerminalApi.kt`](src/nativeMain/kotlin/TerminalApi.kt): the class `Terminal` and the colored lines it is given, `StyledText` made of `TextSpan`s in a `TextColor`.
