# Milestone 1: complete type checker

**Status: done on 2026-12-28**, on `master` and not yet released. The rules now live in
[current capabilities](../../CAPABILITIES.md#types). This page keeps the original reasoning.

`formosa parse` reports every type error, at the line that contains it. Before, it accepted many programs that failed
later, and some that never failed.

**Outcome.** Every expression has a type or an error. Go generation receives types instead of working them out again.

[Back to the roadmap](../../ROADMAP.md)

## The problem before

In a check with small programs that each contain one type mistake, **`parse` accepted 22 of them**. (Formosa 0.0.1.5 with
lists, 2026-12-26.)

| Mistake | What happens after `parse` |
| --- | --- |
| Extra argument, `g(n, n)` for a flow with one input | **Nothing.** The program builds and drops the argument. If the argument is a call, Go fails with `declared and not used: __anf1` |
| Any mistake in a flow that `Main` doesn't reach | **Nothing.** The program builds |
| Missing argument, or `x = u(n)` where `u` returns `unit` | A Go compiler error |
| Unknown name, wrong argument type, wrong `if` condition or mixed branches | An error when linking, at the first line of `Main`, **even if the mistake is in another flow** |
| Unknown field, missing field, ambiguous struct, mixed array, wrong `recur` type | The same |
| Unknown name or wrong type in a test | An error from `formosa test`, at the first line of the flow |
| `x: int = 5` | The parser creates a variable named `x: int`, so the type is ignored |

**Existing programs are safe.** An instrumented build recorded the type of every expression in all 46 example and library
files. Only three had none, and all three are `recur`, which never gives a value. A strict checker should therefore accept all
of them.

**Cause.** `EnumResolver`, since removed, started as a pass for enum names
and grew. Its result is `(expression, Option[type])`, and most rules do nothing when the type is missing.
[`FlowGoSourceGenerator`](../../modules/backend-go/src/main/scala/backend/go/compiler/FlowGoSourceGenerator.scala) then infers
types a second time with its own rules and its own error messages, without source lines.

## Approach

Use **bidirectional checking**. Each expression is handled in one of two ways.

- **Infer.** Work out the type from the expression. `count + 1` is an `int` because `count` is.
- **Check.** Compare the expression with a type that is already known. `[]` is fine where a `list<int>` is expected.

Signatures supply most known types, so there is no inference across flows. The result is never "unknown". It is a type or an
error.

## The rules

A shorter version is in `CAPABILITIES.md`, which is the one to keep up to date. The tables come first, and the
[same rules in standard notation](#the-rules-in-standard-notation) follow.

### Types

`int`, `long`, `float`, `double`, `bool`, `string`, `bytes`, `unit`, enums, structs, `[T: n]` and `list<T>`. Two types are the
same only if they are written the same. **There are no implicit conversions between values.** Two internal types never appear
in source.

- `never` is the type of `recur`. It matches any other branch.
- `error` is the type of an expression that already has an error. It matches everything, so one mistake gives one message.

### Expressions

| # | Expression | Infer | Check against `T` |
| --- | --- | --- | --- |
| 1 | Name | Its declared or inferred type. An unknown name is an error | Must be `T` |
| 2 | Whole number | `int` if it fits, otherwise `long` | Also accepted as `long`, `float` or `double` |
| 3 | Decimal number | `double` | Also accepted as `float` |
| 4 | Text, Boolean, enum variant | Its own type | Must be `T` |
| 5 | `f"..."` | `string`. Each part must be a number, `bool` or `string` | Must be `string` |
| 6 | Call | The output type. The number of arguments must match, and each argument is checked against its input | Output must be `T` |
| 7 | Struct value | The one struct with exactly these fields whose types accept the values. None or several is an error | Exactly the fields of `T`, each checked |
| 8 | `{s with f: v}` | The type of `s`. Each field must exist once and accept its value | Must be `T` |
| 9 | `[a, b]` | An array. At least one item, all of one type | Array: exactly `n` checked items. List: any number |
| 10 | `list<T>[a, b]` | `list<T>`, with checked items | Must be `T` |
| 11 | `x.f`, `x.length` | The field type. `length` is an `int` on arrays and lists | Must be `T` |
| 12 | `x[i]` | The item type. `i` is checked against `int` | Must be `T` |
| 13 | `if c then a else b` | `c` is `bool`. The branches share one type | Both branches are checked against `T` |
| 14 | `match` | Each pattern is a literal of the matched type. Branches share one type. Enum rules stay as they are | Every branch is checked against `T` |
| 15 | `do:` | The type of its result line | The result line is checked against `T` |
| 16 | `loop` | The shared type of every `yield`. `recur` has one checked argument for each binding. Without a `yield` it's an error. Start values are checked from left to right, so one can use the bindings before it. They can't be `unit` | Every `yield` is checked against `T` |
| 17 | List functions | As documented for lists. The first value of `fold` can't be `unit` | An expected list supplies the item type of `map` |
| 17a | `unit` | `unit` | Must be `T` |
| 18 | `x => e` | An error, because functions aren't values | Inputs come from the list function, and `e` is inferred or checked |

### Operators

Operands share one type, chosen in this order.

1. If only one side consists of number literals, infer the other side and check the literals against it.
2. If both sides do, use the expected type for arithmetic. Without one, use the wider of the two types. Two `[...]` literals
   joined with `+` also use the expected list type.
3. If one side is `[...]` and the other is a list, check the literal against that list type.
4. Otherwise infer both sides. Different types are an error.

| Operators | Accepted types | Result |
| --- | --- | --- |
| `+` | Numbers, `string`, lists | Same type |
| `-`, `*`, `/` | Numbers | Same type |
| `%` | `int`, `long` | Same type |
| `==`, `!=` | Numbers, `bool`, `string`, enums | `bool` |
| `<`, `<=`, `>`, `>=` | Numbers | `bool` |
| `not`, `and`, `or` | `bool` | `bool` |

A sum, negation or `if` made only of number literals counts as a literal. Milestone 2 extends equality and ordering.

### Statements

| # | Statement | Rule |
| --- | --- | --- |
| 19 | `x = e` | `x` gets the type of `e`. The output is checked against its declared type. A `unit` value can't be bound |
| 20 | `x: T = e` | **New.** `e` is checked against `T` |
| 21 | `var x = e`, `x := e` | `:=` is checked against the type of the first value |
| 22 | `var x` that becomes the result | The first value is checked against the result type, so `var total = 0` can be a `long` |
| 23 | `if`, `while`, `for` | As today. Names bound inside end with the block |
| 23a | `match` as a statement | Every branch must be `unit` |
| 24 | Output | Every flow with an output must assign it. An input with the same name and type counts |
| 25 | `expect a == b` | Operand rules apply. Tests can compare structs, arrays, lists and `bytes` |

Binding a plain name again still starts a new value, which may have another type. Changing that would break programs without
making any other rule simpler.

### Names

A flow can call any other flow in the program, whatever their order in the file. Structs can use structs declared later. Cycles
stay errors, except for direct recursion with `@decreases`.

## The rules in standard notation

These say the same as the tables above, without the ambiguity of prose. **If the two disagree, treat it as a mistake in the
specification and fix both.** Each rule reads from top to bottom: if everything above the line holds, so does the line below.
The number in brackets is the row in the tables.

| Notation | Meaning |
| --- | --- |
| `Γ` | The names in scope and their types. `x :var T` marks a name declared with `var` |
| `Δ` | The declared structs, enums, flows, blocks and builtins. It is fixed, so the rules use it without writing it |
| `Γ ⊢ e ⇒ T` | **Infer:** `e` has type `T` |
| `Γ ⊢ e ⇐ T` | **Check:** `e` is accepted where `T` is expected |
| `Γ ⊢ {e₁ … eₙ} ⇒ T` | **Agree:** the expressions share the type `T` |
| `Γ ⊢ s ⊣ Γ'` | Statement `s` is valid and leaves `Γ'` in scope |
| `num(e)` | `e` is a number literal, or a negation, arithmetic or `if` made only of them |
| `open(e)` | `num(e)`, or `e` is `[...]` without a written type |

```text
Num = {int, long, float, double}        Whole = {int, long}
Eq  = Num ∪ {bool, string} ∪ enums      Add   = Num ∪ {string} ∪ {list<T>}
```

### Switching between the two directions

```text
Γ ⊢ e ⇒ S    S = T or S = never
─────────────────────────────── (Switch)
Γ ⊢ e ⇐ T
```

Use Switch only when no other checking rule fits the expression. This is the only place where two types are compared, and
equality is the only test. That is why there are no hidden conversions.

### Names and literals

```text
x : T ∈ Γ  or  x :var T ∈ Γ
─────────────────────────── (Name, 1)
Γ ⊢ x ⇒ T

n fits int
─────────── (Int, 2)
Γ ⊢ n ⇒ int

n fits only long
──────────────── (Long, 2)
Γ ⊢ n ⇒ long

d is a decimal
────────────── (Decimal, 3)
Γ ⊢ d ⇒ double

T ∈ Num    n fits T
─────────────────── (Int-Check, 2)
Γ ⊢ n ⇐ T

T ∈ {float, double}    d fits T
─────────────────────────────── (Decimal-Check, 3)
Γ ⊢ d ⇐ T

────────────────── (Text, 4)
Γ ⊢ "..." ⇒ string

─────────────── (Bool, 4)
Γ ⊢ true ⇒ bool

V is a variant of E
─────────────────── (Variant, 4)
Γ ⊢ E.V ⇒ E

Γ ⊢ eᵢ ⇒ Tᵢ    Tᵢ ∈ Num ∪ {bool, string}    for each i
────────────────────────────────────────────────────── (Format, 5)
Γ ⊢ f"...{e₁}...{eₙ}..." ⇒ string
```

`false` follows the same rule as `true`.

### Agreement

Operators, `if`, `match` and arrays all need several expressions to share a type. They use one judgment for it.

```text
some eᵢ is not open    Γ ⊢ eₖ ⇒ T for the first such eₖ with T ≠ never    Γ ⊢ eᵢ ⇐ T for each other i
───────────────────────────────────────────────────────────────────────────────────────────────────── (Agree)
Γ ⊢ {e₁ … eₙ} ⇒ T

num(eᵢ)    Γ ⊢ eᵢ ⇒ Tᵢ    T = widest(T₁ … Tₙ)    Γ ⊢ eᵢ ⇐ T    for each i
───────────────────────────────────────────────────────────────────────── (Agree-Num)
Γ ⊢ {e₁ … eₙ} ⇒ T

every eᵢ is open    e₁ is [...]    Γ ⊢ e₁ ⇒ T    Γ ⊢ eᵢ ⇐ T for i > 1
───────────────────────────────────────────────────────────────────── (Agree-Bracket)
Γ ⊢ {e₁ … eₙ} ⇒ T

Γ ⊢ eᵢ ⇒ never    for each i
──────────────────────────── (Agree-Never)
Γ ⊢ {e₁ … eₙ} ⇒ never
```

`widest` follows `int < long < float < double`. An expression of type `never` takes no part in choosing `T`, so
`if done then yield 0 else recur(i + 1)` has type `int`.

### Calls, structs, arrays and lists

```text
g : (T₁ … Tₙ) → U ∈ Δ    Γ ⊢ eᵢ ⇐ Tᵢ    for i = 1 … n
───────────────────────────────────────────────────── (Call, 6)
Γ ⊢ g(e₁ … eₙ) ⇒ U

S = {f₁: T₁ … fₙ: Tₙ} ∈ Δ    Γ ⊢ eᵢ ⇐ Tᵢ    for i = 1 … n
───────────────────────────────────────────────────────── (Struct-Check, 7)
Γ ⊢ {f₁: e₁ … fₙ: eₙ} ⇐ S

S is the only struct in Δ with Γ ⊢ {f₁: e₁ … fₙ: eₙ} ⇐ S
──────────────────────────────────────────────────────── (Struct, 7)
Γ ⊢ {f₁: e₁ … fₙ: eₙ} ⇒ S

Γ ⊢ e ⇒ S    fᵢ : Tᵢ ∈ S    Γ ⊢ eᵢ ⇐ Tᵢ    the fᵢ differ
──────────────────────────────────────────────────────── (Update, 8)
Γ ⊢ {e with f₁: e₁ … fₙ: eₙ} ⇒ S

n ≥ 1    Γ ⊢ {e₁ … eₙ} ⇒ T    T ∉ {unit, never}
─────────────────────────────────────────────── (Array, 9)
Γ ⊢ [e₁ … eₙ] ⇒ [T: n]

Γ ⊢ eᵢ ⇐ T    for i = 1 … n
─────────────────────────── (Array-Check, 9)
Γ ⊢ [e₁ … eₙ] ⇐ [T: n]

Γ ⊢ eᵢ ⇐ T    for i = 1 … n
─────────────────────────── (List-Check, 9)
Γ ⊢ [e₁ … eₙ] ⇐ list<T>

T ≠ unit    Γ ⊢ eᵢ ⇐ T    for i = 1 … n
─────────────────────────────────────── (List, 10)
Γ ⊢ list<T>[e₁ … eₙ] ⇒ list<T>

Γ ⊢ e ⇒ S    f : T ∈ S
────────────────────── (Field, 11)
Γ ⊢ e.f ⇒ T

Γ ⊢ e ⇒ [T: n] or list<T>
───────────────────────── (Length, 11)
Γ ⊢ e.length ⇒ int

Γ ⊢ e ⇒ [T: n] or list<T>    Γ ⊢ i ⇐ int
──────────────────────────────────────── (Index, 12)
Γ ⊢ e[i] ⇒ T
```

The number of arguments and fields is part of Call and Struct-Check. A call with an extra argument fits no rule.

### Conditions, `match` and loops

```text
Γ ⊢ c ⇐ bool    Γ ⊢ {a b} ⇒ T
───────────────────────────── (If, 13)
Γ ⊢ if c then a else b ⇒ T

Γ ⊢ c ⇐ bool    Γ ⊢ a ⇐ T    Γ ⊢ b ⇐ T
────────────────────────────────────── (If-Check, 13)
Γ ⊢ if c then a else b ⇐ T

Γ ⊢ e ⇒ S    p₁ … pₙ cover S    Γ ⊢ {e₁ … eₙ} ⇒ T
───────────────────────────────────────────────── (Match, 14)
Γ ⊢ e match {pᵢ: eᵢ} ⇒ T

Γ ⊢ s₁ … sₙ ⊣ Γ'    Γ' ⊢ e ⇒ T
────────────────────────────── (Do, 15)
Γ ⊢ do: s₁ … sₙ e ⇒ T

Γ ⊢ eᵢ ⇒ Tᵢ for each i    Γ, xᵢ : Tᵢ, recur : (T₁ … Tₙ) ⊢ b ⇒ U    U ≠ never
──────────────────────────────────────────────────────────────────────────── (Loop, 16)
Γ ⊢ loop (x₁ = e₁ … xₙ = eₙ): b ⇒ U

Γ ⊢ e ⇒ T
─────────────── (Yield, 16)
Γ ⊢ yield e ⇒ T

recur : (T₁ … Tₙ) ∈ Γ    Γ ⊢ eᵢ ⇐ Tᵢ for each i
─────────────────────────────────────────────── (Recur, 16)
Γ ⊢ recur(e₁ … eₙ) ⇒ never
```

- Match, Do, Loop and Yield have checking forms like If-Check: the expected type moves to every branch, result line or `yield`.
- **Cover** means one of two things. For an enum, each variant appears exactly once and there is no `default`. For `int`, `long`,
  `double`, `bool` and `string`, each pattern is a literal with `⊢ pᵢ ⇐ S` and the last is `default`.
- `yield` and `recur` are allowed only as the last step of a loop body. That is a separate check, as today.

### Operators

```text
⊕ ∈ {+ - * /}    Γ ⊢ {a b} ⇒ T    T ∈ Num, or ⊕ is + and T ∈ Add
──────────────────────────────────────────────────────────────── (Arith)
Γ ⊢ a ⊕ b ⇒ T

⊕ ∈ {+ - * /}    open(a)    open(b)    Γ ⊢ a ⇐ T    Γ ⊢ b ⇐ T    T as in Arith
────────────────────────────────────────────────────────────────────────────── (Arith-Check)
Γ ⊢ a ⊕ b ⇐ T

Γ ⊢ {a b} ⇒ T    T ∈ Whole
────────────────────────── (Mod)
Γ ⊢ a % b ⇒ T

Γ ⊢ {a b} ⇒ T    T ∈ Eq
─────────────────────── (Equal)
Γ ⊢ a == b ⇒ bool

Γ ⊢ {a b} ⇒ T    T ∈ Num
──────────────────────── (Order)
Γ ⊢ a < b ⇒ bool

Γ ⊢ e ⇒ T    T ∈ Num
──────────────────── (Neg)
Γ ⊢ -e ⇒ T

Γ ⊢ a ⇐ bool    Γ ⊢ b ⇐ bool
──────────────────────────── (And)
Γ ⊢ a and b ⇒ bool
```

`!=` follows Equal, the other comparisons follow Order, and `or` and `not` follow And. `%` and `-e` on number literals also have a
checking form like Arith-Check.

### List functions

Here `xs` stands for an expression with `Γ ⊢ xs ⇒ list<A>`.

```text
Γ, x : A ⊢ e ⇒ B    B ∉ {unit, never}
───────────────────────────────────── (Map, 17)
Γ ⊢ xs.map(x => e) ⇒ list<B>

Γ, x : A ⊢ e ⇐ bool
─────────────────────────────── (Filter, 17)
Γ ⊢ xs.filter(x => e) ⇒ list<A>

Γ ⊢ a ⇒ B    Γ, t : B, x : A ⊢ e ⇐ B
──────────────────────────────────── (Fold, 17)
Γ ⊢ xs.fold(a, (t, x) => e) ⇒ B

Γ ⊢ n ⇐ int
──────────────────────── (Take, 17)
Γ ⊢ xs.take(n) ⇒ list<A>
```

- `drop` follows Take. Map and Fold have checking forms that use the expected type for `B`.
- `recur` is removed from `Γ` inside a function.
- There is no rule for `x => e` alone, so a function anywhere else is an error (18).

### Statements and flows

```text
Γ ⊢ e ⇒ T    T ∉ {unit, never}
────────────────────────────── (Bind, 19)
Γ ⊢ x = e ⊣ Γ, x : T

Γ ⊢ e ⇐ T    T ≠ unit
─────────────────────── (Bind-Typed, 20)
Γ ⊢ x: T = e ⊣ Γ, x : T

Γ ⊢ e ⇒ T    T ∉ {unit, never}
────────────────────────────── (Var, 21)
Γ ⊢ var x = e ⊣ Γ, x :var T

x :var T ∈ Γ    Γ ⊢ e ⇐ T
───────────────────────── (Assign, 21)
Γ ⊢ x := e ⊣ Γ

Γ ⊢ c ⇐ bool    Γ ⊢ A ⊣ Γ₁    Γ ⊢ B ⊣ Γ₂
──────────────────────────────────────── (Branch, 23)
Γ ⊢ if c: A else: B ⊣ Γ

Γ ⊢ c ⇐ bool    Γ ⊢ B ⊣ Γ₁
────────────────────────── (While, 23)
Γ ⊢ while c: B ⊣ Γ

Γ ⊢ {a b} ⇒ T    T ∈ Whole    Γ, x : T ⊢ B ⊣ Γ₁
─────────────────────────────────────────────── (Range, 23)
Γ ⊢ for x in a..b: B ⊣ Γ

Γ ⊢ e ⇒ [T: n] or list<T>    Γ, x : T ⊢ B ⊣ Γ₁
────────────────────────────────────────────── (Items, 23)
Γ ⊢ for x in e: B ⊣ Γ

Γ ⊢ e ⇒ T
───────────── (Discard)
Γ ⊢ _ = e ⊣ Γ

Γ ⊢ s₁ ⊣ Γ₁    Γ₁ ⊢ s₂ … sₙ ⊣ Γ'
──────────────────────────────── (Sequence)
Γ ⊢ s₁ s₂ … sₙ ⊣ Γ'

x₁ : T₁ … xₙ : Tₙ ⊢ s₁ … sₘ ⊣ Γ'    U = unit or y : U ∈ Γ' was bound by the body
──────────────────────────────────────────────────────────────────────────────── (Flow, 24)
flow g(x₁: T₁ … xₙ: Tₙ) -> y: U  is valid
```

- Inside a flow with output `y: U`, a binding or first `var` of `y` is checked against `U` instead of inferred (19, 22). The same
  holds for the result name of a `do:` with an expected type.
- `expect a` needs `⊢ a ⇐ bool`. `expect a == b` follows Equal, but also accepts structs, arrays and lists (25).

### What the rules should guarantee

These are goals to test, not proven theorems.

- **One answer.** An expression infers at most one type, so checking never depends on trying alternatives. Struct is the one
  rule that searches, and it accepts only a single match.
- **It always ends.** Every rule moves to smaller expressions. Trying each matching struct in nested values can be slow, so infer
  field values once and reuse the results.
- **Soundness.** A program that passes generates Go that compiles, and no value has another type at run time. Indexes out of
  range and running out of memory or stack are outside this promise.

**Adding a declaration can still break existing code.** A new struct with the same fields can make a struct value ambiguous. The
error should name both structs and suggest `x: Name = {...}`.

The internal `error` type has no rule. It exists only so that one mistake gives one message, and a program that contains it is
always rejected.

## Bindings with a type

Some values have no type of their own, and today only a call or an output can supply one. Rule 20 fills that gap.

```fz
point: Point = {x: 1, y: 2}
names: list<string> = []
```

It is optional everywhere. Milestones 2 and 3 rely on it for values such as `Option.None`.

## Design

| Where | Change |
| --- | --- |
| `core/lang/types` (new) | `TypeChecker` with one function to infer and one to check, `TypeTable` with every declared type and signature, and `TypeError` |
| `core/lang/model` | `OrderedBinding` and other ordered values carry their type |
| `ProgramBuilder` | Runs the checker after imports are merged, then effects in call order instead of file order |
| `FlowNormalizer` | Reads types from the checked tree. Its own messages about missing types become internal errors |
| `FlowGoSourceGenerator` | Uses the recorded types. About 300 lines of inference and most of its 48 error messages go away |
| `EnumResolver` | Removed |

- **The checker returns the same `Flow` tree** that `EnumResolver` did, because fingerprints hash it. Types and positions travel
  beside the nodes in `NodeInfo`, outside equality and hashing.
- **Block tests keep number literals as written.** They are part of the block digest. The checker records the wider type beside
  the literal instead of replacing it.
- **Report every error in one run**, not just the first one in each flow.

## Order of work

All steps are done.

| Step | Change | Size |
| --- | --- | --- |
| 1 | Report a wrong number of arguments. This is a small fix that can ship alone, because a program can silently do the wrong thing today | S |
| 2 | Record block digests and generated Go for all examples and library files. Turn the mistakes above into a test table with the expected message and line | S |
| 3 | Write `TypeChecker` with the rules above and use it for flows | L |
| 4 | Use it for flow and block tests | M |
| 5 | Carry types through the ordered form. For now, Go generation still infers its own and fails if the two disagree | M |
| 6 | Remove the second inference and `EnumResolver` | S |
| 7 | Bindings with a type | S |
| 8 | Calls and struct uses in any order | S |

Step 5 was the safety net. The full test suite ran with both versions active, and they never disagreed.

## Checks

| Check | Result |
| --- | --- |
| `parse` reports each mistake once, at its line, also in unused flows and tests | Covered by `TypeCheckerSuite` |
| All 46 examples and library files parse, with the same block digests and generated Go | Yes. `CheckerGoldenSuite` keeps checking the digests |
| Go compiles random programs that follow the rules | About 3,200 flows from 40 seeds. `RandomProgramSuite` repeats a smaller run |
| No type error comes from Go generation or the Go compiler | None in the test suites or random programs |
| `parse examples/console-pong/main.fz` takes about as long as before | 1.60 seconds on the JVM, compared with 1.55 before |

The random programs also found an older bug. Two test statements that each used a `loop` with the same name gave Go that
didn't compile. It is fixed.

## What it broke

A program with a mistake in an unused flow used to build and no longer does. The same goes for a call with an extra argument. A
`match` on an `int` with a pattern such as `1.5` is an error, because it could never match. A struct value that fits several
structs needs a written type. The changelog lists all four.

## Decisions

Confirmed on 2026-12-26.

1. **Errors in unused flows stop a build.** Imported mistakes would otherwise stay hidden.
2. **A binding with a type is written `x: int = 5`.** It matches inputs and struct fields.

## Out of scope

Conversions between number types, inference across flows, and checking that a literal index fits an array.
