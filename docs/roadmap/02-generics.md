# Milestone 2: generic flows and structs

A flow or struct can have type parameters, so one definition works for many types.

```fz
struct Pair<A, B>
  first: A
  second: B

flow firstOr<T>(items: list<T>, fallback: T) -> item: T
  item = if items.length > 0 then items[0] else fallback

flow largest<T>(items: list<T>, start: T) -> top: T
  top = items.fold(start, (best, x) => if x > best then x else best)
```

**Outcome.** Library authors write a helper once. Callers use it like any other flow, without writing types at the call.

**Status: done on 2026-12-31**, not yet released. The rules now live in
[current capabilities](../../CAPABILITIES.md#type-parameters-and-functions-as-inputs). This page keeps the original reasoning.
Four things differ from it.

- Calls between generic flows can't form any cycle, so a generic flow can't call itself. Recursion needs `@decreases`, which is a contract.
- Flows with function inputs can't have contracts either, even without type parameters.
- `Pair<int, string>` is its own case in `FormosaType` instead of arguments on `Named`.
- `leaderboard.fz` uses a generic helper but got longer, because one use doesn't pay for a signature and a test.

**Needs** nothing. It builds on the finished [type checker](01-type-checker.md). [Back to the roadmap](../../ROADMAP.md)

## What exists today

`list<T>` and `[T: n]` are generic, but both are built into the compiler. Nothing in a `.fz` file can have a type parameter, so
`parse` rejects `flow f<T>` as an invalid signature. A helper for `list<int>` and one for `list<string>` are two flows with two
names.

## The language

### Type parameters

- Write them after the name, as in `flow name<A, B>(...)` and `struct Name<A, B>`.
- A parameter is a capitalized name. It can't repeat a declared type, a constant or another parameter.
- Use a generic struct with all its types, such as `Pair<int, string>`. `Pair` alone isn't a type.
- A type argument can be any type except `unit`.

### What a body needs from `T`

Signatures say only `<T>`. The compiler works out from the body what `T` must support, and checks it at each call.

| The body uses | The type must be |
| --- | --- |
| Nothing but moving values around | Anything except `unit` |
| `==`, `!=` | A number, `bool`, `string`, `html`, an enum, or a struct, array or list of these |
| `<`, `<=`, `>`, `>=`, or a `sortBy` key | A number or `string` |
| Other operators | A type that the operator accepts, as in ordinary flows. `+` also joins strings and lists |
| `f"{x}"` | A number, `bool` or `string` |
| A whole number literal as a `T`, which must fit an `int` | A number |

```text
'largest' uses '>' on T, but Point doesn't support it
```

- The error is at the call, never inside the generic flow. If `top` passes its own `T` to `largest`, then `top` has the same need.
- `T` has no fields, items or `match`, because no type argument could make them valid for every caller. Using them is an error in
  the generic flow.
- `formosa parse` shows the needs of each generic flow.

**There are no named constraints**, built in or defined by users. They would add names to learn and signatures to keep in step with
bodies, for a few library helpers. When a flow needs behavior that operators don't cover, pass a function. The cost is that a new
operator in a body can break a caller, which the build reports at that call.

This also settles a gap that exists today. `==` on structs, arrays and lists works in tests but not in flows. It
becomes an ordinary operator rule. Strings can already be ordered, by code point.

### Calls

Types are always inferred at a call. For each call, the checker solves the parameters in this order.

1. Arguments that aren't literals or functions.
2. The expected type, such as an output or `x: long = ...`.
3. Remaining literals, with their usual types.
4. Functions such as `x => x + 1`, whose inputs are known by then.

`[a, b]` counts as a literal only if its items do. Otherwise its items help in step 1.

```fz
a = firstOr(names, "none")
b: long = firstOr([], 0)
```

In the second line only the expected type says that `T` is `long`. If a parameter is still open, the error says which one and
suggests a type on the binding. **There is no `firstOr<int>(...)` form.** It would make `<` ambiguous in expressions, and
bindings with a type already cover the need.

### Functions as inputs

`map`, `filter` and `fold` accept functions, but your own flows can't. A second stage adds that.

```fz
flow count<T>(items: list<T>, wanted: (T) -> bool) -> total: int
  total = items.filter(x => wanted(x)).length
```

- Only a flow input can have a function type. Functions can't be stored, returned, put in a struct or bound to a name. This
  keeps them out of proofs, JSON and exports.
- Pass `x => x > limit` or the name of a flow or builtin.
- **Effects follow the function.** A flow's own `@effects` cover its body. A caller also has the effects of the function it
  passes, so printing inside `count` is visible in the caller's signature.

## How it works

**Check once, then copy.** The checker verifies a generic flow a single time, with `T` as an unknown type, and records what the
body needs from it. Mistakes that don't depend on `T` are reported in that flow. A type that doesn't meet a need is reported at the
call. A new pass then makes one concrete copy for each set of types that the program uses.

```text
checked program → needs → Specializer → concrete flows and structs → effects → normalization → Go and proofs
```

Everything after the new pass works as it does today, because it sees only concrete types.

| Topic | Rule |
| --- | --- |
| Which copies | Start from flows without parameters and from tests. Follow calls until there are no new combinations |
| It always ends | Calls form no cycles except direct recursion, and a recursive call must use the same types. Stop with an error after 10,000 copies, because nested pairs can still grow quickly |
| Functions as inputs | The copy contains the function's body. Local values it uses become extra inputs. No function values reach Go |
| Names in messages | `firstOr<int>`, at the line of the generic flow |
| Names in Go | `firstOr_int` and `Pair_int_string`. If two would be equal, parsing fails and names both |

Go has its own generics, but using them for flows would push type parameters into the verifier, the exporter and every future
backend.

## Effect on other features

| Feature | First version |
| --- | --- |
| Tests | A test on a generic flow uses ordinary values, and each test picks its own types |
| Contracts | Not allowed on a generic flow. A contracted flow can call one, and the proof follows the concrete copy. [Milestone 9](09-wider-proofs.md) adds the rest |
| `Main`, exported policies | Can't be generic, but can call generic flows |
| Assets, builtins | Can't be generic. They can use a type such as `Pair<int, string>` |
| `@derives json` | Not allowed on a generic struct. An ordinary struct with a `Pair<int, string>` field works |
| `impact` | One entry for each generic flow. Editing it affects every caller |

## Design

| Where | Change |
| --- | --- |
| `FormosaType` | `Param(name)`, type arguments on `Named`, and `Function(inputs, output)` |
| `ParserKit` | Type parameters in signatures, struct headers and written types |
| `TypeTable` | Struct fields with the type arguments filled in |
| `TypeChecker` | Solves parameters at a call by matching types exactly. There is no subtyping, so this is a small, local step |
| `TypeNeeds` (new, `core/lang/types`) | Passes needs from a flow to its callers and checks them where the types are known |
| `Specializer` (new, `core/lang/types`) | Makes the concrete copies |
| Go backend | Go names for concrete structs. Equality for structs with lists, reusing the version in `TestHarnessGenerator` |
| `ProgramDef` | Keeps the generic definitions next to the concrete copies, for display and impact |

## Order of work

| Step | Change | Size |
| --- | --- | --- |
| 1 | `==` on structs, arrays and lists in flows. Ordering for strings is done | S |
| 2 | Generic structs | M |
| 3 | Generic flows that only move values, the `Specializer` and their tests | L |
| 4 | Operators on `T`, with needs checked at calls | M |
| 5 | Functions as inputs | M |
| 6 | Reports, impact, editor grammar and documentation | S |

Steps 1 to 4 can ship without step 5. Milestone 3 needs step 5 for functions such as `options.map`.

## Checks

- A generic flow and its hand-written copies for `int`, `string` and a struct give the same results and the same Go code apart
  from names.
- Each rule has a rejected program: a type that lacks an operator, an unsolved parameter, two types for one parameter, a recursive call
  with other types and a function stored in a struct. Each error is at the right line.
- A mistake inside a generic flow is found even if nothing calls it.
- A lambda that prints makes its caller effectful.
- Existing programs keep the same fingerprints and generated Go.
- `leaderboard.fz` uses at least one generic helper and gets shorter.

## Decisions

Confirmed on 2026-12-31.

1. **No named constraints**, built in or user-defined. The first design had `Equatable`, `Ordered` and `Number`.
2. **Type parameters start with a capital letter**, so that `T` can't look like a value or a built-in type.

## Out of scope

Named constraints, type parameters with defaults, generic constants, functions as ordinary values, and recursive
structs. Recursive data has little use until flows can recurse without a proof annotation.
