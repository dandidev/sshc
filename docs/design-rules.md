# Design rules

The yardstick for a code review. A finding names the rule it breaks (`D1`, `R2`, `K4`), where, and a concrete fix. Something that looks wrong but breaks no rule is not a finding: it is listed apart as a proposal for a new rule.

## D: Dependencies

Who may know what is not decided yet; it is written here once it is. Until then only what needs no decision:

D1. No cycle between packages or modules.
D2. A part that gets an object only to hand it on (it should be given to the one who uses it), except a part whose job is putting others together: `Main`, `NodeMain`, `runProgram`, `Clubhouse`, `Reception`. A new one is added here by name.
D3. The standalone side never knows the node side: nothing in `src/nativeMain` uses `raft`, `link` or the `cluster` package, so that `sshclub-standalone` holds none of it (`checkModuleBoundary`, and a functional test of what the binary is linked to). The node side may use the standalone side. What the node adds goes in through `ClubBase` and its `Beat`; the `EventLoop` knows nothing of clusters.

## R: Red flags (Ousterhout, *A Philosophy of Software Design*)

Each is a yes/no question asked of every class and function.

| | Red flag | The question |
|---|---|---|
| R1 | Shallow module | Is its interface about as big as what it hides? |
| R2 | Information leakage | Do two parts both know the same fact (a format, an order, a limit)? |
| R3 | Temporal decomposition | Is it split by *when* things happen rather than by what knowledge they need? |
| R4 | Overexposure | Must a caller know about something it rarely needs, to use the common case? |
| R5 | Pass-through method | Does a method only call another with the same arguments? Not for a way in: a module's API, or the `Clubhouse` as the `EventLoop` sees it. A new one is added here by name. |
| R6 | Repetition | Is the same piece of logic written twice? |
| R7 | Special-general mixture | Is a general mechanism full of one caller's special cases? |
| R8 | Conjoined methods | Can one method only be understood by reading another? |
| R9 | Comment repeats code | Does the comment say only what the code says? |
| R10 | Implementation in the interface doc | Does a KDoc tell how instead of what? |
| R11 | Vague name | Could the name fit something else too? |
| R12 | Hard to pick a name / hard to describe | Does its KDoc need "and" for two jobs? |
| R13 | Nonobvious code | Does a reader need to look elsewhere to see what a line does? |
| R14 | Stored computation | Is a value stored that can be computed from what is stored already? Not for data that crosses a module boundary and that the receiver can't compute. |

## K: Kotlin

K1. A closed set of cases is a `sealed` type or an `enum`, and a `when` over it has no `else`, so a new case is a compiler error.
K2. A value with a rule is its own type (`Nick`, `Text`, `Presence`), never a `String` or `Int`.
K3. Nothing is `public` that isn't in the module's API file; inside the program, `private` before `internal`.
K4. No `!!`, no `lateinit` outside tests; a missing value is a nullable type handled at once.
K5. `val` and read-only collections, unless the part owns the change.
K6. `data class` only for data without behaviour; a class with behaviour hides its fields.
K7. A top-level function only when no class owns the knowledge (a rule, a conversion); otherwise a member.
K8. An extension function lives next to its only user, or in the type's file if all users need it.

## P: Rules of this project (from CLAUDE.md, listed to be checked)

P1. One decision, one owner: a value decided in one place, everyone else asks it.
P2. Each mutable state has one owning thread.
P3. Every queue has a limit and an overflow rule.
P4. Every client is hostile: nothing it sends reaches the log or a screen unquoted.
P5. `ssh` and `club` don't call the program back.
