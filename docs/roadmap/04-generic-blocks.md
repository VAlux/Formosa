# Milestone 4: generic blocks

A block can have type parameters, so one stored implementation serves many types.

```fz
block sortedPositions<K: Ordered>(keys: list<K>) -> list<int>
  Return the positions of `keys` in ascending order of their values. Equal values keep their order.

  test numbers
    expect sortedPositions([30, 10, 20]) == [1, 2, 0]
  test text
    expect sortedPositions(["b", "a"]) == [1, 0]
```

**Outcome.** The library offers `sortBy` for any list, built on one short Go function that is reviewed once.

**Needs** [milestone 2](02-generics.md). [Back to the roadmap](../../ROADMAP.md)

## The question

A generic *flow* becomes one concrete copy for each set of types. That costs nothing, because the compiler makes the copies. A
block's code comes from a person or a model, so copies cost review and tests.

| | One generic implementation | One implementation for each type |
| --- | --- | --- |
| Work for a new type | None | Generate or write it, test it and review it |
| Trust | The code can't depend on the type, so tests on two types say something about all | Each copy can behave differently |
| Stored code | One entry | One entry for each type, and builds can fail for a missing one |
| Backends | The target language needs generics. Go has them | Works everywhere |
| Proofs of blocks | Need a new method | Work as today, for number types |

**Recommendation: one generic implementation.** A build then never needs new code because a caller used another type, which
keeps `formosa build` free of a model. A later backend without generics can make copies itself.

## The language

- Type parameters and constraints look the same as on flows, and types are inferred at the call.
- `T: Equatable` accepts fewer types than on a flow. A type that contains a list isn't allowed, because Go can't compare it with
  `==`. The error says so at the call.
- Inputs can't be functions. The example below shows why sorting doesn't need them.
- Effects, assets and builtins stay without type parameters.

### Sorting by any key

The block works out an order. A flow does the rest.

```fz
flow sortBy<T, K: Ordered>(items: list<T>, key: (T) -> K) -> sorted: list<T>
  sorted = sortedPositions(items.map(x => key(x))).map(i => items[i])
```

The program then writes `sortBy(board.entries, e => -e.score)` for the highest score first. The Go code never sees an `Entry` or a
function, and it stays pure. Grouping, searching for the smallest item and removing duplicates can follow the same pattern.

## Writing the Go code

`formosa implement` shows this signature.

```go
func sortedPositions[K int32 | int64 | float32 | float64 | string](keys []K) []int32
```

| Constraint | Go |
| --- | --- |
| None | `any` |
| `Equatable` | `comparable` |
| `Ordered` | `int32 \| int64 \| float32 \| float64 \| string` |
| `Number` | `int32 \| int64 \| float32 \| float64` |

Writing the types out needs no new import. The rule of one top-level function for each file stays. The packaged Go supports
generics.

## Design

| Where | Change |
| --- | --- |
| `BlockDef` | Type parameters |
| `BlockDigests` | Includes them **only when there are any**, so existing digests don't change |
| `GoGenerationPrompt` | The generic signature and one line about parameters, only for generic blocks. The shared prompt stays the same, because it is part of every digest |
| `GoBlockValidator` | Compiles the function, then checks that it accepts the types used in each test |
| `Specializer` | Leaves calls to generic blocks alone and records the concrete types for the backend |
| `FlowGoSourceGenerator` | Copies lists before the call, as today. The concrete types are known there |
| `BlockStorage`, `implement`, `report`, `impact` | One entry for each block, whatever types it is used with |

**Require tests with two different types** for a generic block. One type could hide code that only works for that type's values,
such as a comparison with zero.

`--verified` rejects generic blocks at first. The proof language covers only numbers and Booleans, and a proof would have to be
repeated for each number type. Policy exports reject them too until a policy needs one.

## Order of work

| Step | Change | Size |
| --- | --- | --- |
| 1 | Type parameters on blocks, from parsing to the digest | S |
| 2 | Go signature, validation, and `implement` with a supplied file | M |
| 3 | Linking programs that use one block with several types | S |
| 4 | `sortedPositions` and `sortBy` as bundled library functions, written by hand | S |
| 5 | The model prompt. Test it with a stub provider | S |
| 6 | Reports, impact and documentation | S |

Try the prompt with a real model only when the maintainer asks for that run.

## Checks

- One block sorts whole numbers, text and decimals in the same program. The store has one entry.
- A block with a wrong constraint, tests of only one type or a second top-level function is rejected with a clear message.
- Changing a test or a constraint makes the stored code out of date. Using the block with a new type doesn't.
- Go code that changes its input list doesn't change the caller's list, for a list of structs too.
- `leaderboard.fz` keeps its order with `sortBy` instead of two filters.

## Decisions to confirm

1. **One generic implementation for each block?** Everything above assumes yes.
2. **Two test types as a rule or a warning?** I recommend a rule. Generic blocks are new, so nothing breaks.

## Out of scope

Functions as block inputs, generic effects and builtins, and proofs of generic blocks.
