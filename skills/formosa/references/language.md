# Formosa language and tests

## Finite choices

Use an `enum` for a closed domain. Write one variant per line and qualify constants outside
`case` patterns and membership lists. An enum match requires every variant exactly once and
forbids `default`. Membership lists contain one or more distinct variants of the operand type.
Keep enum types inside flows and ordinary structs. Decode external strings separately before
calling a policy. Use scalar values on `Main`, block, builtin and JSON codec boundaries.

```fz
enum Access
  Guest
  Member
  Owner

flow canEdit(role: Access) -> allowed: bool
  @ensures role == Access.Guest implies not result
  @ensures role == Access.Owner implies result
  allowed = role in {Member, Owner}

  test member can edit
    expect canEdit(Access.Member)
```

## Files and types

- Put `@import lib/prices.fz` or `@import std/foundation.fz` on its own line without quotes, before declarations.
  Local paths are relative to the importing file. Imports are transitive and share one namespace. A module
  included twice is loaded once. Avoid cycles and duplicate names. Imported `Main` flows are dropped.
- Write each signature and each ordinary expression on one line. Indent with spaces. Standalone `//` lines
  are comments in code. Inside a block description or literal asset they become content.
- Use identifiers like `Order`, `pricePerItem` and `total_1`. Avoid language keywords and `_` for names.
  Positional arguments follow declaration order even if written with labels like `x=3`.
- Scalar inputs are `int` (signed 32-bit), `long` (signed 64-bit), `float`, `double`, `bool`, `string`.
  Write `-3`, `2.5`, `true`, `false`, `"one\ntwo"`. Integer literals default to `int` when they fit,
  larger integers to `long` and decimals to `double`. An integer literal also fits where a `long` is expected,
  and a decimal where a `float` is expected.
  String escapes are `\"`, `\\`, `\n`, `\r`, `\t` and `\uXXXX`. Others are errors. Match concrete types when composing calls.
- Use `unit` only for no value. Use `bytes` for binary I/O between flows and runtime calls. Generated
  block signatures cannot contain `bytes`, including inside aggregates. Pass only scalars via CLI arguments.
- Declare a `struct` with one typed field per line. Supply all fields in a literal. When shapes overlap, pass
  the literal directly to a typed parameter to disambiguate it. An array such as `[int: 4]` has a fixed size.
  Use a [list](#lists) for any other number of items. Index from zero with an `int`. Guard dynamic indices before reading.
- Copy a struct with some fields replaced using `{timer with paused: true}`. Nest updates for inner structs, as in
  `{timer with clock: {timer.clock with left: 0}}`. The original value stays the same.

```fz
struct Order
  prices: [int: 2]
  discounted: bool

flow selected(order: Order) -> price: int
  price = if order.discounted then order.prices[1] else order.prices[0]

  test chooses the discounted price
    order = {prices: [12, 9], discounted: true}
    expect selected(order) == 9

flow Main(regular: int, sale: int, useSale: bool) -> price: int
  price = selected({prices: [regular, sale], discounted: useSale})
```

## Lists

Use `list<T>` for any number of items. `T` can be any type except `unit`, including structs and other lists. Lists never
change, so each operation returns a new one.

```fz
struct Task
  title: string
  minutes: int

flow short(tasks: list<Task>, limit: int) -> titles: list<string>
  titles = tasks.filter(t => t.minutes <= limit).map(t => t.title)

  test selects short tasks
    expect short([{title: "Call", minutes: 5}, {title: "Report", minutes: 90}], 10) == ["Call"]
    expect short([], 10) == []

flow total(tasks: list<Task>) -> minutes: int
  minutes = tasks.fold(0, (sum, t) => sum + t.minutes)

  test adds minutes
    expect total([{title: "Call", minutes: 5}, {title: "Report", minutes: 90}]) == 95

flow countdown(from: int) -> steps: list<int>
  var left = list<int>[]
  for x in 0..from:
    left := left + [from - x]
  steps = left

  test counts down
    expect countdown(3) == [3, 2, 1]
```

- `[1, 2]` is a list where one is expected: an output, argument, struct field, or the other side of `+` or `==`. In a plain
  binding it's a fixed array, so write `xs = list<int>[1, 2]`. An empty list in a binding also needs its type.
- Available: `xs + ys`, `xs[i]`, `xs.length`, `map`, `filter`, `fold(start, (total, x) => ...)`, `take(n)`, `drop(n)`. There is no
  sort or search. Write them with these functions, or use a block.
- An index out of range stops the program. `take` and `drop` accept any count.
- Functions such as `x => x + 1` hold one inline expression and work only as arguments of `map`, `filter` and `fold`. Call a
  helper flow for longer logic, and use `for` for actions without a result.
- `==` between lists works in tests only. Lists can't be `Main` inputs, and flows that use them can't be proven.

## Constants

Name a repeated number, string, `true` or `false` with `const`. Use it in flows, contracts and tests, also through imports.

```fz
const MaxLevel = 28000

flow raise(level: int, step: int) -> next: int
  @requires level >= 0 and level <= MaxLevel and step >= 0 and step <= 100
  @ensures result <= MaxLevel
  next = if level + step > MaxLevel then MaxLevel else level + step

  test stops at the top
    expect raise(MaxLevel, 5) == MaxLevel
```

- The value is one literal, not an expression. Write `2 * MaxLevel` where you need it.
- A number behaves like the literal, so the same constant fits an `int` or a `long`. Contracts accept whole numbers and Booleans.
- Inputs, outputs and local bindings hide a constant with the same name. Other declarations can't share its name.
- Use literals in `case` patterns, array sizes, contract indexes and block descriptions.

## Blocks and executable examples

Keep each block focused on one deterministic transformation. Specify the rule for all inputs, including ties,
invalid values and boundaries where relevant. Choose tests that distinguish plausible wrong implementations.
A block may use a bare output type or a named output. Its body is prose. Formosa joins description lines.

```fz
block initials(name: string) -> string
  Split name on whitespace. Join the first character of each nonempty word in order.
  Preserve case. Return an empty string when there are no words.

  test mixed case and repeated spaces
    expect initials("  Ada   van Rossum ") == "AvR"

  test blank
    expect initials("   ") == ""

flow Main(name: string) -> label: string
  label = initials(name)

  test passes through initials
    expect Main("Mary Ann") == "MA"
```

- In a prompt, `${name}`, `${order.discounted}` and `${order.prices[0]}` reference declared inputs.
  Use existing fields and literal in-bounds indices. These are build-time prompt substitutions that can use
  example values. Use `\${name}` for a literal marker. Build runtime strings in a flow with `f"..."` or `+`.
- A named test can bind setup values and have multiple assertions at the top level of the test body.
  Test bodies can use `var`, `:=`, `while`, `for` and `if`. Each `expect` sees the current values.
  Write any Boolean expression after `expect`. A single comparison such as `expect f(x) == 3` also reports
  both values when it fails, and can compare structs, arrays and lists with `==`.
- Block tests may call **only the enclosing block**, even in setup. Pure flow tests may call pure helpers.
  Tests cannot reach effects. For the example above, parsing works immediately. The flow test needs a
  built implementation of `initials`.
- A build starts at `Main`. A block mentioned only in tests may remain fluid. Editing a description,
  signature, test or referenced struct can invalidate a cached implementation. Recheck dependencies after edits.

### Implement a block

Run `formosa implement main.fz --json` for the exact Go signature, struct types, allowed imports and tests of each block
that needs code. For a block `twice(n: int) -> int`, save this as `twice.go`.

```go
func twice(n int32) int32 {
	return n * 2
}
```

Store it with `formosa implement main.fz twice=twice.go`. Pass several `NAME=FILE` pairs to store more at once. Blocks that
pass are stored even if others fail, so submit only the failures again.

- Keep one top-level function per file. Put helpers inside it, and don't declare types.
- Import only the listed packages. Keep pure blocks free of I/O, clocks and other hidden state. Formosa doesn't check this.
- The command compiles and runs the code, so submit only code you trust.
- After a change to the description, signature, tests or struct types, the block is `stale`. The listing shows its
  previous source. Review it against the new description before submitting it again. Undoing the change restores the old code.

## Expressions and repetition

- Bind with `name = expression`. Assign the output label explicitly. A flow returning a bare type uses
  its own name as the implicit output label. Prefer a separate label. There is no top-level `return` or `yield`.
- The type of a binding comes from its value. Write `name: type = expression` or `var name: type = expression` where the value
  alone doesn't show it, such as `names: list<string> = []`. A struct value that fits several structs needs a written type,
  as in `corner: Point = {x: 0, y: 0}`. This also works in tests, `do:` and `loop (i: long = 0)`.
- Call helper flows, blocks or imported functions in any order, including flows declared later. Pass exactly one argument for
  each input. Flow bodies cannot call `Main`. Direct recursion needs a [termination measure](verification.md), and flows can't
  call each other in a cycle.
- `parse` checks every flow and test, even those that `Main` doesn't reach. Fix all reported lines before building.
- Operators bind from tightest to loosest as unary `-`, then `* / %`, then `+ -`, then one comparison
  (`== != < <= > >=`), then `not`, `and`, `or`. Comparisons cannot be chained. Both sides must have the same type.
  A number literal takes the type of the other side. Convert other values with `intToLong` or `longToInt`.
  Integers wrap. Dividing or taking a remainder by zero gives zero. `==` and `!=` also work on `bool`, `string` and
  enums, as in `phase == Phase.Focus`. `+` also joins strings.
- Put values into text with `f"{won} won of {played}"`. Braces accept any inline expression that gives a number, `bool` or
  `string`, such as `f"{padLeft(name, 8)}: {score + 1}"`. Convert an enum with `match` first. Write `{{` and `}}` for braces.
  Decimals have no exponent, so `2.0` prints as `2`. For fixed widths use `padLeft` or `padRight`.
- `if condition then a else b` needs a Boolean condition and branches of the same type. Boolean operators
  bind in the order `not`, `and`, `or` and short-circuit. Use `do:` for a branch with local steps and a final
  `yield value`. Align a multiline `else` with the line containing `if`.
- Use `value match` with literal `case` arms for `int`, `long`, `double`, `bool` or `string`. To bind its result,
  end the assignment line at `=` and indent the match header on the next line. Include a final `default:`
  even for Booleans. A standalone match has `unit` arms and may omit the default.

```fz
@import std/foundation/int.fz

flow Main(op: string, a: int, b: int) -> value: int
  value =
    op match
      case "add": a + b
      case "distance": do:
        delta = a - b
        yield abs(delta)
      default: 0

  test distance
    expect Main("distance", 3, 5) == 2

  test unknown operation
    expect Main("other", 3, 5) == 0
```

Use `if condition:` with optional `else if condition:` and `else:` to run statements. Declare a variable with `var`
before the block and update it with `:=` inside. A plain `name = value` binding ends with its block, so
an output assigned in a branch needs `var`. For a value, prefer `if ... then ... else ...`. Put a long expression in
parentheses to continue it on the next line, indented by two spaces.

Use `var` and `:=` for mutable locals in a flow. Put `while condition:` at statement level. Keep the
termination condition explicit and update the carried values on each iteration.

```fz
flow Main(n: int) -> total: int
  var remaining = n
  var acc = 0
  while remaining > 0:
    acc := acc + remaining
    remaining := remaining - 1
  total = acc

  test sums through n
    expect Main(4) == 10
    expect Main(0) == 0
```

Use `for x in low..high:` to count. It covers `low` up to, but not including, `high`, so write `1..n + 1` to include `n`.
Bounds are `int` or `long` and are evaluated once. The loop variable can't be updated and ends with the loop.
Use `_` when the body doesn't need it. `for` has no step. Use `for x in xs:` for the items of a list or array.
Like `while`, it can't be proven.

```fz
flow Main(n: int) -> total: int
  var acc = 0
  for x in 1..n + 1:
    acc := acc + x
  total = acc

  test sums through n
    expect Main(4) == 10
    expect Main(0) == 0
```

Use `loop (i = n, acc = 0):` as a value expression for explicit state. End every path with `yield acc`
or `recur(i - 1, acc + i)` in binding order, with matching arity and types. Use `if` for the split.
See the [loop proof](verification.md) for a complete example.

## Effects

A flow infers the union of all callee effects, including nested calls and branches. An explicit
`@effects` list must match that set exactly. A runtime `builtin` requires a backend implementation and
declared effects. Import [existing capabilities](stdlib.md) by name from their module.
For a new custom action, declare an `effect` with nonempty `@effects`, no return value and no tests.
Effectful flows may still return values. They cannot carry tests or contracts.

```fz
@import std/runtime/terminal.fz

effect announceCount(count: int)
  @effects terminal.write
  Write the decimal count followed by a space, the word items, and one newline to stdout.

flow Main(count: int) -> unit
  @effects terminal.write
  printLine("Inventory")
  announceCount(count)
```

Use a bare call for an action. Write `_ = call(...)` to discard a result deliberately. Check result flags
from fallible operations before using their payloads.
