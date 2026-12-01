# text

What is known of text itself, for every module that needs it: how UTF-8 writes it as bytes (`Utf8`, `Utf8Decoder`), what one character of it is (`Characters`), text as it came from outside, which it can write out without losing a byte (`RawText`), and the one rule for what may be shown, on a screen or in the log (`DisplayText`), so that one person's input can't act on or fake another's screen, and two names can't look the same. It knows nothing about screens, the chat or SSH.
