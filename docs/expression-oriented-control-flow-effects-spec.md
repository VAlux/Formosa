# Formosa Design Spec: Expression-Oriented Control Flow, State, and Effect Capabilities

Status: draft proposal

Last updated: 2026-04-06

## Summary

This document proposes the next major evolution of Formosa from a one-shot DAG composition language into a general-purpose, expression-oriented language with:

- structured control flow in flows
- loop-carried state
- ordered side effects
- capability-tracked effects in the type system
- pluggable runtime-backed builtins selected per target platform

The core idea is to keep the language as declarative and expression-oriented as possible while replacing the current wire-only flow model with a structured intermediate representation. Imperative behavior is introduced as expressions and regions, not as the primary programming model.

## Motivation

Today, Formosa flows are compiled as acyclic wiring diagrams:

- a flow body is parsed as a list of assignments
- assignments are desugared into wires between inputs, callees, and the flow output
- the linker topologically sorts the callees
- generated `main()` reads all input from `argv`, executes once, prints a result, and exits

This model is intentionally simple, but it prevents several essential language features:

1. No loops in flows.
2. No explicit state across iterations.
3. No conditional branching in flows.
4. No reliable sequencing model for multiple effects.
5. No interactive mid-execution input.
6. No abstraction boundary between the language and platform-specific runtime support.

There are also two structural issues in the current implementation:

1. Call sites are not uniquely identified. A call is effectively keyed by callee name, which breaks repeated uses of the same callee in one flow.
2. Source order is not the semantic order of effect execution. The linker currently orders "ready" nodes lexicographically, which is unacceptable once effectful expressions become first-class.

## Goals

- Preserve Formosa's expression-oriented, declarative feel.
- Add general-purpose control flow to flows without reverting to raw imperative scripting.
- Make side effects explicit, type-visible, and checkable.
- Support runtime-backed operations like terminal input, clocks, randomness, and files without baking any specific platform into the language.
- Keep pure computational blocks easy to write and easy to LLM-compile.
- Make interactive and long-running programs possible, but do not optimize the language specifically for games.

## Non-Goals

- Replacing blocks with a fully hand-written programming language inside block bodies.
- Turning Formosa into a direct C syntax wrapper.
- Solving concurrency, async scheduling, or distributed effects in this iteration.
- Designing a complete algebraic effect handler system in the first implementation.

## Design Principles

### 1. Expression orientation first

All new control-flow constructs should be expressions or expression-regions:

- `if` returns a value
- `do` sequences expressions and yields a value
- `loop` is an expression that either yields a final value or recurs with updated state

Statement-like syntax may exist as sugar, but the core semantics remain expression-oriented.

### 2. State is explicit in the core model

The semantic core uses loop-carried values and immutable bindings. Mutable-looking syntax may be added later, but it must lower to explicit state threading.

### 3. Effects are ordered by source order

Once an expression or binding has effects, its execution order must be explicit and deterministic. The compiler may only reorder expressions proven to be pure.

### 4. Platform support is a runtime concern, not a language concern

The language refers to abstract capabilities and builtin operations. Concrete POSIX, Windows, or embedded implementations are supplied by the selected runtime provider at assembly/link time.

### 5. The type system should help

Effect capabilities should be visible in type signatures and inferred where possible. The compiler should reject missing runtime providers, accidental impurity, and illegal effect use early.

## User-Facing Model

This proposal introduces four core language concepts for flows:

- value expressions
- ordered regions
- structured branching
- loop-carried recursion

Flows become structured expressions with bindings rather than being compiled from a wire graph.

### Existing style remains valid

Current flows should continue to parse as a simple subset:

```formosa
### Flow: Main(a: int, b: int) -> result: int
sum = add(a, b)
result = timesTwo(sum)
```

This remains valid and lowers to the new structured IR as an implicit ordered region.

### New style: expression-oriented control flow

```formosa
### Flow: classify(n: int) -> result: string
result =
  if isNegative(n) then
    "negative"
  else
    "non-negative"
```

```formosa
### Flow: Main() -> unit
_ =
  do:
    _ = printLine("starting")
    _ = printLine("running")
    yield unit
```

```formosa
### Flow: sumTo(n: int) -> result: int
result =
  loop (i = 0, acc = 0):
    if ge(i, n) then
      yield acc
    else
      recur(add(i, 1), add(acc, i))
```

## Source Language Proposal

This section describes the proposed surface syntax for flows and callables.

### 1. Literals and expressions in flows

Flows must support more than identifier-only arguments. At minimum:

- integer literals
- floating-point literals
- string literals
- boolean literals
- the `unit` literal
- struct literals
- variable references
- field access
- call expressions
- parenthesized expressions
- `if` expressions
- `do` expressions
- `loop` expressions

Examples:

```formosa
### Flow: Main() -> result: int
x = add(40, 2)
result = if true then x else 0
```

```formosa
### Flow: nextScore(score: int) -> result: int
result = add(score, 1)
```

```formosa
## Struct: Point
- x: int
- y: int

### Flow: origin() -> result: Point
result = { x = 0, y = 0 }
```

```formosa
### Flow: getX(p: Point) -> result: int
result = p.x
```

### 2. Bindings

Within a flow body or `do` region:

- `name = expr` introduces a new immutable binding
- `_ = expr` evaluates `expr` and discards the result

At the top level of a flow, the declared output port must be bound by the end of evaluation unless the flow returns `unit`.

Example:

```formosa
### Flow: Main(n: int) -> result: bool
even = isEven(n)
result = and(even, true)
```

Binding is single-assignment in the semantic core.

### 3. `if` as an expression

The `if` construct evaluates a boolean condition and produces a value:

```formosa
result = if isEven(n) then "even" else "odd"
```

For multi-step branches, the branches may be `do` regions:

```formosa
result =
  if isEven(n) then
    do:
      _ = printLine("even branch")
      yield 1
  else
    do:
      _ = printLine("odd branch")
      yield 0
```

### 4. `do` as an ordered region expression

`do` introduces an ordered scoped region whose value is produced by `yield`:

```formosa
result =
  do:
    x = add(a, b)
    y = timesTwo(x)
    yield y
```

Properties:

- bindings inside `do` are scoped to the region
- expressions in `do` are evaluated in source order
- `yield expr` terminates the region and returns its value

The top-level body of a flow is implicitly such a region, except that the flow result is identified by the declared output binding instead of an explicit top-level `yield`.

### 5. `loop` as an expression

`loop` introduces a loop with explicit loop-carried variables:

```formosa
result =
  loop (state = initState()):
    if isDone(state) then
      yield finalResult(state)
    else
      recur(step(state))
```

Multiple carried values are supported:

```formosa
result =
  loop (i = 0, acc = 0):
    if ge(i, n) then
      yield acc
    else
      recur(add(i, 1), add(acc, i))
```

Named recurrence syntax is also acceptable if preferred in implementation:

```formosa
result =
  loop (i = 0, acc = 0):
    if ge(i, n) then
      yield acc
    else
      recur(i = add(i, 1), acc = add(acc, i))
```

Core semantics:

- `loop` is an expression
- its initial bindings create the first iteration state
- `yield expr` exits the loop with final value `expr`
- `recur(...)` starts the next iteration with new carried values

`break` and `continue` are not required in the core language if `yield` and `recur` exist.

### 6. Mutable syntax sugar

Mutable syntax is not part of the semantic core, but it may be exposed as sugar:

```formosa
var i = 0
var acc = 0
while lt(i, n):
  acc := add(acc, i)
  i := add(i, 1)
result = acc
```

This sugar lowers to immutable loop-carried state. No hidden global mutation is introduced by this feature.

## Callables

Formosa should distinguish three kinds of callable entities.

### 1. Pure blocks

LLM-compiled blocks that are intended to be pure and self-contained.

Example:

```formosa
### add(a: int, b: int) -> int
Returns the sum of `a` and `b`.
- add(a=1, b=2) == 3
```

### 2. Effectful blocks

LLM-compiled blocks that may perform declared effects.

Example:

```formosa
### Effect: printLine(msg: string) -> unit
@effects console.write
Prints `msg` followed by a newline.
```

Key rule:

- effectful blocks must declare their effect capabilities

This retains compatibility with the existing `### Effect:` idea, but generalizes it so effects are tracked explicitly.

### 3. Builtins

Runtime-backed callables provided by the Formosa toolchain rather than generated from markdown.

Example:

```formosa
### Builtin: readKey(timeoutMs: int) -> Key
@effects terminal.read, time.sleep
@provider terminal
Polls the terminal for a key event and waits up to `timeoutMs` milliseconds.
```

Builtins are how the language exposes stable platform-dependent capabilities without making the user code platform-specific.

## Effect Capability Model

### Overview

Effects are modeled as capability sets attached to callables and inferred for flows.

Examples of capability names:

- `console.read`
- `console.write`
- `terminal.read`
- `terminal.raw`
- `time.now`
- `time.sleep`
- `random`
- `fs.read`
- `fs.write`
- `net`
- `unsafe.host`

The compiler should treat capability names as symbolic atoms. Their meaning comes from builtin/runtime definitions and compiler policy.

### Why capability tracking

Capability tracking makes the type system more helpful by answering:

- Is this callable pure?
- What runtime services does it require?
- Is this flow legal on the chosen target?
- Did a refactor accidentally introduce I/O where none was expected?

### Internal function type model

The internal model should evolve from:

`(A1, A2, ..., An) -> T`

to:

`(A1, A2, ..., An) -<E>-> T`

where `E` is a set or row of effect capabilities.

Examples:

- `add : (int, int) -<>-> int`
- `printLine : (string) -<console.write>-> unit`
- `readKey : (int) -<terminal.read, time.sleep>-> Key`

### Declaration syntax

Source syntax does not need to put the effect row in the heading initially.

Instead, use metadata directives:

```formosa
### Effect: readLine() -> string
@effects console.read
Reads one line from stdin.
```

```formosa
### Flow: Main() -> unit
@effects terminal.read, terminal.raw, console.write, time.sleep
...
```

The source-level rule is:

- `@effects` is optional on flows and blocks
- builtins must declare `@effects`
- when omitted, effects are inferred
- when present, the compiler validates the declaration against the inferred set

### Validation rule

For an explicit declaration:

- inferred effects must be a subset of declared effects
- `@effects!` requires an exact match between declared and inferred effects
- the compiler should warn when the declaration is strictly larger than the inferred set

This gives developers useful documentation and guardrails without making effect declarations unbearably brittle during refactoring.

### Effect inference

Effect inference rules:

- literals and variable references are pure
- field access is pure
- pure call effects are empty
- effectful call effects are the callee's declared or inferred capability set
- `if` effect set is `effects(cond) union effects(thenBranch) union effects(elseBranch)`
- `do` effect set is the union of all contained bindings and yields
- `loop` effect set is the union of initializer effects and loop body effects
- flow effect set is the union of all expressions reachable in its body

### Capability checking against target providers

During assembly/linking, the toolchain must verify:

- every builtin referenced by the program has a concrete provider implementation for the selected target
- every required capability is supported by those providers

The compiler should fail before final linking if a program requires capabilities that the selected target cannot satisfy.

## Structured Control-Flow Semantics

### Evaluation order

Evaluation order is left-to-right and source-ordered for all expressions after normalization.

The compiler may normalize source into administrative normal form (ANF) or an equivalent ordered IR, but the externally visible semantics must match source order.

This is a critical change from the current topological DAG execution model.

### Purity and reordering

The compiler may only reorder expressions proven to be pure.

In particular:

- effectful calls may not be reordered
- effectful branches may not be merged or floated
- repeated calls to the same callee remain distinct call sites

### Call-site identity

Every call expression must carry a unique call-site identifier in the IR, even if multiple calls target the same callee.

This fixes correctness issues such as:

```formosa
x = add(a, b)
y = add(x, c)
```

where the current wire model conflates call-site identity with callee identity.

### `if` semantics

`if cond then a else b`:

1. evaluates `cond`
2. checks that it is `bool`
3. evaluates exactly one branch
4. returns the selected branch value

Both branches must have the same result type.

### `do` semantics

A `do` region:

1. creates a new scope
2. evaluates bindings and discarded expressions in order
3. terminates with `yield expr`
4. returns the yielded value

### `loop` semantics

A `loop`:

1. evaluates the initial carried values
2. enters the loop body with those bindings in scope
3. either:
   - exits with `yield expr`, returning that value
   - restarts with `recur(...)`, replacing the carried bindings

Type rule:

- every `recur(...)` in the loop body must provide values matching the declared carried variable types
- every `yield expr` in the loop body must produce the loop's result type

## Data Model Extensions

To make flow-level control useful, the expression language should support struct construction and field access.

### Struct literals

Example:

```formosa
## Struct: Counter
- value: int
- running: bool

### Flow: initCounter() -> result: Counter
result = { value = 0, running = true }
```

### Field access

Example:

```formosa
### Flow: isRunning(c: Counter) -> result: bool
result = c.running
```

### Optional future extension: struct update

Useful but not required for the first implementation:

```formosa
next = c{ value = add(c.value, 1) }
```

The first implementation may instead require explicit constructor blocks or helper blocks for struct updates.

## Runtime and Builtin Provider Model

The language must not bake POSIX or any other platform into user-visible semantics.

Instead, Formosa should define abstract builtin operations and let target-specific providers implement them.

### Provider abstraction

A provider is a target-specific runtime implementation bundle that exports one or more builtin callables.

Examples:

- `terminal` provider
- `time` provider
- `random` provider
- `fs` provider

Each provider may have multiple concrete implementations:

- `terminal/posix-termios`
- `terminal/windows-console`
- `time/posix-clock`
- `time/win32-clock`

### Provider responsibilities

A provider bundle supplies:

- C source or object code
- headers if needed
- a manifest mapping builtin names to link symbols
- declared capabilities
- target compatibility metadata

### Suggested target configuration model

The exact config shape is not fixed yet, but a target selection mechanism should exist in `.formosa/config.yaml` or a future target manifest.

Illustrative example:

```yaml
target:
  platform: posix
  providers:
    terminal: posix-termios
    time: posix-clock
    random: libc-rand
```

### Why builtins instead of LLM-generated runtime code

Core runtime capabilities such as raw terminal mode, key polling, timers, and randomness should be stable, testable, and target-specific. They should not be regenerated ad hoc by the LLM for each user program.

Builtins solve this by moving host integration into checked-in runtime code.

### Relationship to existing `### Effect:` blocks

Existing `### Effect:` blocks should remain valid for user-authored effectful leaf logic, such as:

- formatting and printing
- simple logging
- non-portable one-off side effects

But host integration primitives should move to `### Builtin:` definitions backed by runtime providers.

## Compiler Architecture Changes

## 1. New AST for flows

The current flow model:

- `Flow(name, inputs, output, wires)`

should be replaced by a structured representation.

Illustrative model:

```scala
sealed trait Expr
object Expr:
  final case class Var(name: String) extends Expr
  final case class Literal(value: ValueLiteral) extends Expr
  final case class StructLiteral(fields: List[(String, Expr)]) extends Expr
  final case class Field(target: Expr, name: String) extends Expr
  final case class Call(callId: CallId, callee: String, args: List[Expr]) extends Expr
  final case class If(cond: Expr, thenExpr: Expr, elseExpr: Expr) extends Expr
  final case class Do(region: Region) extends Expr
  final case class Loop(bindings: List[LoopBinding], body: LoopBody) extends Expr

sealed trait RegionStmt
object RegionStmt:
  final case class Let(name: String, expr: Expr) extends RegionStmt
  final case class Discard(expr: Expr) extends RegionStmt

sealed trait RegionTerminator
object RegionTerminator:
  final case class Yield(expr: Expr) extends RegionTerminator

final case class Region(stmts: List[RegionStmt], terminator: RegionTerminator)

sealed trait LoopTerminator
object LoopTerminator:
  final case class Yield(expr: Expr) extends LoopTerminator
  final case class Recur(args: List[Expr]) extends LoopTerminator

final case class LoopBody(stmts: List[RegionStmt], terminator: LoopTerminator)
```

This is illustrative, not a final class layout.

### 2. Parsing strategy

The parser must move from:

- assignment lines only

to:

- expression parsing
- nested region parsing
- indentation-sensitive multiline `if`, `do`, and `loop`
- metadata parsing for `@effects` and provider directives

Suggested approach:

1. Parse top-level markdown sections as today.
2. Parse flow bodies into an indentation-sensitive statement and expression grammar.
3. Keep current flat assignment syntax as a subset of the new grammar.

### 3. Normalization pass

After parsing, lower high-level expressions into an ordered normalized form such as ANF.

Benefits:

- deterministic effect order
- simpler code generation
- easy effect inference
- explicit call-site identity

### 4. Code generation strategy

The linker should stop treating flows as DAGs requiring topological sort.

Instead, it should emit structured C from the normalized flow IR:

- `if` lowers to C `if`
- `do` lowers to scoped blocks
- `loop` lowers to `for (;;)` or `while (1)` plus carried variables
- `recur(...)` lowers to carried variable assignment plus `continue`
- `yield` from a loop lowers to assignment of final result plus `break`

### 5. Main entry model

`Main` should no longer be limited to:

- parse fixed `argv`
- execute once
- print one result
- exit

Instead:

- CLI-style `Main` remains one valid program shape
- long-running `Main` becomes legal whenever the flow body requires it
- interactive programs are just flows that use runtime-backed builtins and loops

### 6. LLM compiler changes

Pure blocks should remain the default and continue to use the current "self-contained C function" prompt style.

Effectful blocks should:

- declare `@effects`
- use an effect-enabled prompt variant
- remain limited compared to runtime-backed builtins

Builtins should bypass LLM compilation entirely.

## Type and Effect Checking Pipeline

The checking pipeline should evolve as follows:

1. Parse source and metadata.
2. Resolve imports.
3. Resolve callables and builtin declarations.
4. Build typed flow AST.
5. Infer types and effect sets for expressions and flows.
6. Validate explicit `@effects` annotations.
7. Validate builtin availability against selected providers.
8. Lower to normalized IR.
9. Generate C and link.

Compiler diagnostics should report:

- unknown builtin or provider
- missing provider capability
- use of effectful callable in a purity-constrained context
- branch type mismatch
- loop `recur` arity/type mismatch
- missing `yield` or ill-formed loop body

## Backward Compatibility and Migration

### Code that should continue working unchanged

- pure blocks with examples
- existing flat flow assignment bodies
- existing effect blocks returning `unit`
- imported libraries using the current syntax

### Migration path for effect blocks

Current syntax:

```formosa
### Effect: printGreeting(name: string)
Prints "Hello, <name>!"
```

Recommended migrated form:

```formosa
### Effect: printGreeting(name: string) -> unit
@effects console.write
Prints "Hello, <name>!"
```

Backward compatibility rule:

- omitted `-> unit` may be accepted temporarily and normalized internally

### New builtin syntax is additive

Programs that do not use builtins remain unaffected.

## Example Programs

### Example 1: pure expression-oriented branching

```formosa
### isPositive(n: int) -> bool
Returns true when `n > 0`.
- isPositive(n=1) == true
- isPositive(n=0) == false

### Flow: classify(n: int) -> result: string
result = if isPositive(n) then "positive" else "non-positive"
```

### Example 2: ordered effect sequencing

```formosa
### Effect: printLine(msg: string) -> unit
@effects console.write
Prints `msg`.

### Flow: Main() -> unit
_ =
  do:
    _ = printLine("first")
    _ = printLine("second")
    yield unit
```

### Example 3: explicit loop-carried state

```formosa
### ge(a: int, b: int) -> bool
Returns true when `a >= b`.
- ge(a=1, b=1) == true
- ge(a=1, b=2) == false

### add(a: int, b: int) -> int
Returns the sum.
- add(a=1, b=2) == 3

### Flow: sumTo(n: int) -> result: int
result =
  loop (i = 0, acc = 0):
    if ge(i, n) then
      yield acc
    else
      recur(add(i, 1), add(acc, i))
```

### Example 4: runtime-backed interactivity without platform-specific user code

```formosa
@import std/terminal
@import std/time

## Struct: AppState
- running: bool
- counter: int

### Flow: Main() -> unit
state =
  loop (s = initState()):
    event = readKey(50)
    next = updateState(s, event)
    _ = render(next)

    if next.running then
      recur(next)
    else
      yield unit
```

The program is not POSIX-specific at the language level. Only the selected runtime provider is.

## Recommended Implementation Plan

### Phase 1: Replace wire-only flow IR

- introduce structured AST for flows
- give every call site a unique id
- preserve source order explicitly
- keep flat assignment flows working as a subset

Outcome:

- repeated call sites become correct
- the language no longer depends on topological sorting for semantics

### Phase 2: Add expression parsing and normalization

- literals
- nested call arguments
- `if`
- `do`
- effect-aware ANF lowering

Outcome:

- expression orientation exists
- effect ordering becomes well-defined

### Phase 3: Add `loop`

- loop-carried bindings
- `yield`
- `recur`
- loop body typing and effect inference

Outcome:

- general iterative state machines become possible

### Phase 4: Add effect capability tracking

- parse `@effects`
- infer effects for flows
- validate declared effect sets
- surface effect information in `parse` output and diagnostics

Outcome:

- the type system becomes materially more helpful

### Phase 5: Add builtin/runtime provider mechanism

- `### Builtin:` declarations
- provider manifests
- target-to-provider selection
- POSIX provider implementations for terminal and time

Outcome:

- interactive and host-integrated programs become portable in principle

### Phase 6: Add ergonomic sugar

- optional mutable-looking syntax lowering to loops
- optional exact-effect checking mode
- optional flow-level examples/tests

Outcome:

- ergonomics improve without compromising the semantic core

## Testing Strategy

This feature set needs more than parser tests.

### Parser tests

- `if` expressions
- nested `do`
- `loop`
- struct literals and field access
- metadata directives like `@effects` and `@provider`

### Type/effect tests

- effect inference for pure and impure flows
- branch type mismatch
- loop `recur` mismatch
- provider capability checking

### Codegen tests

- repeated calls to same callee
- deterministic effect ordering
- `if` lowering
- `loop` lowering

### Runtime/provider tests

- builtin resolution
- provider selection by target
- POSIX terminal/time provider behavior

## Open Questions

These questions should be resolved during implementation, but they do not block the overall direction.

1. Should explicit `@effects` declarations be exact by default or upper bounds by default?
2. Should effect polymorphism exist in the first implementation, or only concrete effect sets?
3. Should Formosa add sum types and `match` soon after this change? They are not required for control flow, but they would make state machines much more expressive.
4. Should struct update syntax be included in the first expression-language release?
5. Should long-running `Main` flows still print a final result automatically, or should output become fully user-controlled when effects are present?
## Final Recommendation

Formosa should evolve toward:

- expression-oriented structured flows
- explicit loop-carried state
- deterministic effect sequencing
- capability-tracked effects
- runtime-backed builtins selected by target provider

The key architectural move is to replace the current wire-only flow model with a structured typed IR. Everything else, including loops, mutable-syntax sugar, and interactive runtime support, becomes straightforward once that foundation exists.
