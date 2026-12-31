# Milestone 6: core library

Programs shouldn't need their own helpers for numbers, text and collections. Console pong still writes its own random number
generator and centers text by padding it to fixed widths.

**Status: in progress.** Conversion between `int` and `long` is released. `strings.length` and `sortBy` are done on `master`
but not yet released. The rest is open.

**Needs** nothing for stage 1. Stage 2 needs [generics](02-generics.md) and [enums with values](03-enum-values.md).
[Back to the roadmap](../../ROADMAP.md)

The full list of functions is in [batteries included](../plans/batteries-included.md#first-small-additions-with-wide-use). This
page covers the order and the choices that affect it.

## Stage 1: numbers and text

| Module | First functions |
| --- | --- |
| `strings` | `slice`, `indexOf`, `startsWith`, `replace`, `toUpper`, `split`, `join`, `displayWidth`, `padCenter`. `length` is done |
| `ints`, `longs` | `sign`, `pow`, `gcd`, `wrapIndex`, bit operations |
| `maths` | `sqrt`, `floor`, `round`, `sin`, `cos`, and conversions between whole and decimal numbers |
| `randoms` | `nextSeed`, `between` and `shuffle` from a seed, so games and simulations can be tested |

- **Write flows where possible.** Decimal functions, bit operations and column widths need pure builtins. So do text functions
  that would be slow as a flow over `characters(text)`.
- `split` and `join` need only `list<string>`, so they can ship now. `shuffle` starts with `list<int>` and becomes generic later.
- **Wait for `Option` with functions that can fail**, such as `parseInt` and `find`. Shipping them with an `ok` field first would mean
  changing them soon after.
- Document how each function counts text. `length` counts Unicode code points. `displayWidth` counts terminal columns.
- Say what happens at the edges: overflow, negative counts, an empty string, and decimals that don't fit a whole number.

## Stage 2: collections

| Module | First functions | Written as |
| --- | --- | --- |
| `lists` | `find`, `indexOf`, `any`, `all`, `sum`, `reverse`, `zip`, `distinct`, `groupBy` | Generic flows over the built-in list functions |
| `options`, `results` | See [milestone 3](03-enum-values.md#option-and-result) | Flows |
| `maps`, `sets` | `get`, `set`, `remove`, `keys`, `has` | See below |

### Sorting

`sortBy` is a built-in list function beside `map` and `filter`, used as `board.entries.sortBy(e => -e.score)`. Done on
2026-12-30, unreleased.

- The key is a number or a `string`. Items with equal keys keep their order.
- The function runs once for each item, in list order. A small runtime function then sorts by the collected keys.
- It needs neither generics nor functions as inputs, so it shipped before the rest of stage 2.
- There is no descending order for text yet. Numbers can be negated.

The alternative was a merge sort written as a generic flow. It needs no runtime code, but it would be slower and would have to
wait for functions as inputs.

### Maps need a decision

`map<K, V>` can't be a plain Formosa struct over a list, because each lookup would read the whole list.

| Option | Lookup and update | Cost |
| --- | --- | --- |
| Built-in type, copied on each change | Fast lookup, slow update | Building a map of `n` items copies `n` times |
| **Built-in type with a shared tree in the runtime** | Both fast | A Go data structure of a few hundred lines to write and test |
| List of pairs, searched in order | Both slow | None. Enough for a few dozen items |

I recommend the shared tree, with the same rule as lists: values never change. JSON uses an object when the keys are strings.
**The order of keys must be the same on every run and platform.** Go's own map order is random, so tests and stored output
depend on this. Write a separate plan before starting.

## Checks

- Every function has tests for normal, empty and extreme values.
- Rewrite console pong with stage 1. It loses its own random numbers and padding and draws the same frames.
- Rewrite an example with stage 2. `leaderboard.fz` already keeps its order with `sortBy` instead of two filters.
- Building a map of 100,000 items finishes within a second, as sorting a list of that size does.

## Decision to confirm

**Do map entries keep insertion order or sort by key?** I recommend insertion order, which most people know from JSON and
scripting languages.
