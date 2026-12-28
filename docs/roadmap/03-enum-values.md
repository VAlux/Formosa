# Milestone 3: enums with values

A variant can carry values. With generic types, that is enough to write `Option` and `Result` in Formosa instead of building
them into the compiler.

```fz
enum Option<T>
  None
  Some(value: T)

enum Result<T, E>
  Ok(value: T)
  Err(error: E)
```

**Outcome.** A missing value or a failure is part of the type, and the compiler makes the caller handle it.

**Needs** [milestone 1](01-type-checker.md) and, for generic enums, [milestone 2](02-generics.md).
[Back to the roadmap](../../ROADMAP.md)

## What exists today

Enums are lists of names. Each runtime function that can fail returns its own struct with `ok`, `code` and a value. Nothing
stops a program from reading the value without looking at `ok`.

```fz
file = fsReadText("notes.txt")
text = file.content
```

Enums are also barred from blocks, JSON codecs, builtins and `Main`. Programs convert them by hand. In console pong, a block
takes three numbers instead of the game state for this reason.

## The language

### Declare and create

- A variant is a name, or a name with typed fields as in a signature. Field names must differ within a variant.
- Create a value with `Shape.Circle(2.0)`. As today, the enum's name is always written, so variants don't add names to the
  shared namespace.
- `Option.None` takes its type from where it is used. In a plain binding, write `found: Option<int> = Option.None`.

### Match

```fz
flow area(shape: Shape) -> size: double
  size =
    shape match
      case Circle(radius): 3.14159 * radius * radius
      case Box(width, height): width * height
```

- Names in brackets are bound by position. There must be one for each field. Use `_` for a value you don't need.
- Every variant appears exactly once, without `default`, as for enums today. Adding a variant then points to every place that
  must handle it.
- `x in {None}` works for variants without values.

### Compare

`==` works when all fields can be compared. Enums have no order.

### Don't ignore a failure

A line that calls a function and drops a `Result` is an error. Write `_ = call()` to ignore it on purpose. Other results can
still be dropped, as today.

## Option and Result

They live in `std/foundation/option.fz` and `std/foundation/result.fz` as ordinary generic enums, with flows such as these.

| Function | Gives |
| --- | --- |
| `valueOr(option, fallback)` | The value, or the fallback |
| `isSome(option)` | Whether there is a value |
| `mapOption(option, x => ...)` | The changed value, if there is one |
| `okOr(result, fallback)`, `mapResult(result, x => ...)` | The same for `Result` |
| `toResult(option, error)` | `Err(error)` when there is no value |

Final names depend on [module names](05-module-names.md), which would allow `options.valueOr`. Finish that milestone before
publishing these.

**No shortcut for passing errors on yet.** Several fallible steps in a row mean nested matches. Languages solve this with an
operator such as `?`, which returns early. Flows have no early return, so this needs its own design. Collect examples from
[everyday programs](08-everyday-programs.md) first.

## Enums outside flows

| Place | Rule |
| --- | --- |
| Blocks | Allowed in inputs, outputs and tests. Go code sees one named type for each enum, with a constant or a constructor for each variant |
| JSON, enum without values | The variant name: `"Delayed"`. An unknown name is a decoding error |
| JSON, enum with values | `{"type": "Circle", "radius": 2.0}`. A field named `type` is therefore rejected in an enum with `@derives json` |
| JSON, `Option<T>` in a struct field | The value itself, or `null`. A missing field also decodes as `None`. This is the one special case in the compiler |
| `Main` | An enum without values can be an input, given by name. Its usage text lists the names |
| Builtins | Allowed, so runtime functions can return `Result` |
| Exports | As today: only enums without values |
| Proofs | Enums without values work as today. Others are reported as unsupported until [milestone 9](09-wider-proofs.md) |

**The block prompt must not change for blocks without enums.** The shared prompt is part of every stored block's digest. Add the
explanation only when a signature contains an enum, as was done for lists.

## Moving the library

Functions that fail today keep their names and structs. New functions return `Result` and live in new modules, so nothing
breaks when this ships. The old ones are marked as replaced in the documentation and removed in a later release, announced in
the changelog.

`@derives json as encode, decode` returns a `BoardJsonResult` struct today. Changing it to `Result<Board, string>` breaks every
program that uses a decoder, so do it together with that later release.

## Design

- **Keep enums without values exactly as they are.** `FormosaType.Finite`, Go's named integer type, proofs and exports stay the
  same. The new kind is separate.
- The new kind is `Named` with type arguments, defined in `TypeTable` beside structs.
- **Go representation:** a struct with a tag and the fields of every variant. Values copy like other values, and unused fields
  stay zero, so Go's `==` works unless a field holds a list. The cost is size. An enum with many large variants copies more than
  it needs, which is acceptable until a program shows otherwise.
- `FlowNormalizer` turns a match into tests of the tag and reads of the fields, so later stages need no new control flow.
- Only the matching branch can read a variant's fields. There is no unchecked access.

## Order of work

| Step | Change | Size |
| --- | --- | --- |
| 1 | Enums with values in flows and tests, without type parameters | M |
| 2 | Enums without values in blocks, JSON and `Main` | M |
| 3 | Generic enums | S |
| 4 | `Option`, `Result`, their functions and the rule about ignored results | S |
| 5 | Enums with values in blocks, builtins and JSON | M |
| 6 | Impact, editor grammar and documentation | S |

Steps 1 and 2 don't need milestone 2 and are useful alone.

## Checks

- Leaving out a variant, naming it twice or binding the wrong number of fields is an error at the right line.
- Adding a variant to an enum makes `impact` list every match that must change, as it does today.
- Every value survives a round trip through JSON. Wrong tags, missing fields and extra variants give an error, not a crash.
- The flight policy's proofs, export and digests are identical.
- Rewrite the file handling in `leaderboard.fz`. The new version has no way to read content after a failed read.

## Decisions to confirm

1. **Always write `Option.Some(x)`?** `Some(x)` is shorter, but each variant would then occupy a shared name. I recommend the
   long form.
2. **Must a dropped `Result` be an error?** I recommend yes. A warning is easy to miss, and `_ =` is a short way out.
3. **Should `None` be `null` in JSON?** The alternative is to leave the field out. I recommend writing `null` and accepting both.

## Out of scope

Patterns inside patterns, extra conditions on a `case`, a shortcut for passing errors on, and enums that contain themselves.
