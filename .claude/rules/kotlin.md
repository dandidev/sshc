---
paths:
  - "**/*.kt"
  - "**/*.kts"
---

# Kotlin rules
Based on the official Kotlin coding conventions: https://kotlinlang.org/docs/coding-conventions.html

## Source organization
- Directory structure follows the package structure, omitting the common root package.
- File naming:
  - A file with a single class/interface (plus related top-level declarations) is named after that class.
  - A file with multiple classes or only top-level declarations gets a descriptive UpperCamelCase name (e.g. `MessageParsing.kt`). Never meaningless names like `Util.kt`.
- Multiple declarations per file are fine when they are closely related; keep a file to a few hundred lines at most.
- Multiplatform: platform-specific files use a source-set suffix (`Platform.native.kt`, `Platform.linuxX64.kt`); files in `commonMain` have no suffix.
- Extensions used by all clients of a class go in the class's file; client-specific extensions go next to that client. Don't create files just to hold extensions.

## Class layout
1. Properties and initializer blocks
2. Secondary constructors
3. Methods
4. Companion object

- Don't sort methods alphabetically or by visibility; keep related code together, top-down.
- Interface implementations keep the interface's member order. Overloads stay next to each other.

## Naming
- Packages: lowercase, no underscores.
- Classes/objects: UpperCamelCase, nouns. Avoid vague names like `Manager` or `Wrapper`.
- Functions, properties, locals: lowerCamelCase. Function names are verbs; `sort` mutates, `sorted` returns a copy.
- Constants (`const val`, top-level/object `val` with no custom getter holding deeply immutable data): SCREAMING_SNAKE_CASE. Top-level/object properties holding objects with behavior or mutable data: lowerCamelCase.
- Backing properties: private one prefixed with `_`.
- Acronyms: two letters stay uppercase (`IOStream`), longer ones only first letter (`SshSession`, `XmlParser`).
- Test methods may use backticked names: `` fun `message is delivered to second client`() ``.

Patterns that names follow:
- **Verbs and nouns:** functions are verbs (`findUniqueNick`) and classes are nouns (`LineReader`), with no `Manager` or `Wrapper`. A lookup may read `xOf` (`clientIpOf`).
- **`sort` and `sorted`:** the verb changes the object, and the participle returns a new one (`list.sort()`, `list.sorted()`). A `String` function may follow the standard library, as `trim` does.
- **`OrNull` and `Catching`:** a function that returns null instead of throwing or finding something ends in `OrNull`, private ones too (`acceptOrNull`). One that returns `Result` ends in `Catching` (`runCatching`). A nullable property needs no suffix (`dropReason`).
- **`is`, `has`, `can`:** Boolean properties and functions without a side effect start with one of these (`isReleased`, `hasMoreWork`). Local variables don't have to follow this.
- **`toX` and `asX`:** `toX` returns a new object (`toLogField`), and `asX` a view of the same data (`asSequence`).
- **Boolean parameters:** a separate function with a telling name instead (`connectAskingForPty`, not `connect(askForPty = true)`).

## Formatting
- 4 spaces, no tabs. Opening brace at end of line.
- Long signatures and class headers: one parameter per line, trailing comma, closing `)` on its own line.
- Expression bodies for single-expression functions.
- Chained calls: break before `.` / `?.`, one indent.
- Annotations on their own line above the declaration.
- Modifier order: visibility → `expect`/`actual` → `final`/`open`/`abstract`/`sealed`/`const` → `external` → `override` → `lateinit` → `tailrec` → `vararg` → `suspend` → `inner` → `enum`/`annotation`/`fun` → `companion` → `inline`/`value` → `infix` → `operator` → `data`.

## Avoid redundant constructs
- No `: Unit` return types, no semicolons, no redundant modifiers (`public`), no braces in simple string templates (`"$name"`).

## Idiomatic use
- `val` by default; read-only collection types (`List`, `Map`) and `listOf()` unless mutation is needed.
- Default parameter values instead of overloads.
- Named arguments for Boolean parameters and multiple same-typed primitives.
- `if` for binary conditions, `when` for three or more branches; prefer them as expressions.
- Nullable Booleans: compare explicitly (`== true`).
- Prefer `filter`/`map` over manual loops; `for` over `forEach` unless the receiver is nullable or in a chain.
- Exclusive ranges with `..<`.
- String templates over concatenation; multiline strings with `trimIndent()`.
- A property instead of a no-arg function when it's cheap, doesn't throw and returns the same result for the same state.
- Extension functions freely, but with restricted visibility.
- `it` only in short, non-nested lambdas; avoid multiple labeled returns.
- Factory functions with a descriptive name instead of complex overloaded constructors.
- Scope functions (`let`, `run`, `with`, `apply`, `also`) only for their intended purpose.

## OOP: code-level details
The design-level OOP principles are in CLAUDE.md; these are the details to apply while writing the code.
Sources: kotlinlang.org pages on inheritance, interfaces, delegation, sealed classes, data classes, objects and visibility.

- Composition over inheritance; classes stay final; interfaces are stateless; an abstract class only for shared state.
- Closed variants are `sealed` with an exhaustive `when`, constants an `enum`, values an immutable `data class`.
- Dependencies come through the constructor; every declaration has the narrowest visibility that works.
- A design pattern only in its light Kotlin form (a lambda, an object, delegation), never its full class structure.
- Delegation: `class LoggingChat(inner: Chat) : Chat by inner`. A delegate never sees members overridden in the delegating class.
- Use `final override` when a subclass overrides a member that must not be overridden further.
- Never call `open` members from constructors, property initializers or `init` blocks: the subclass is not initialized yet at that point.
- Sealed `when`: exhaustive, without `else`. Exception: in multiplatform code, a `when` over an `expect` sealed type still needs an `else` branch.
- Stateless variants inside a sealed hierarchy are `data object`s.
- `data class`: only identity-defining `val` properties in the primary constructor (body properties are ignored by `equals`/`hashCode`/`toString`). `copy()` is shallow, so avoid mutable reference properties. Prefer a named data class over `Pair` / `Triple`.
- `object` for a true singleton only; `companion object` for factory functions and class-level constants.
- Object expression for a one-off implementation with several members; a lambda for a single-method one.
- Restricted construction: `class SshSession private constructor(...)` with a factory function in the companion object.
- Read-only views of mutable state: backing property (`private val _clients` + `val clients: List<Client>`), or a narrower setter (`var state: State private set`).
- `internal` means the same Gradle source set / module; the test source set can see `main`'s internal declarations.

## KDoc
- Multi-line: `/**` on its own line, each line starting with ` * `. Short ones fit on one line.
- What a KDoc says: CLAUDE.md, "Documentation in code".
