# Milestone 6: core library

Programs shouldn't need their own helpers for numbers, text and collections. Console pong still carries three: `within`, a
random number generator and fixed-width padding, because the library can't measure a string.

**Needs** [module names](05-module-names.md). Stage 2 also needs [generics](02-generics.md),
[enums with values](03-enum-values.md) and [generic blocks](04-generic-blocks.md). [Back to the roadmap](../../ROADMAP.md)

The full list of functions is in [batteries included](../plans/batteries-included.md#first-small-additions-with-wide-use). This
page covers the order and the choices that affect it.

## Stage 1: numbers and text

| Module | First functions |
| --- | --- |
| `strings` | `length`, `slice`, `indexOf`, `startsWith`, `replace`, `toUpper`, `split`, `join`, `displayWidth`, `padCenter` |
| `ints`, `longs` | `sign`, `pow`, `gcd`, `wrapIndex`, bit operations |
| `maths` | `sqrt`, `floor`, `round`, `sin`, `cos`, and conversions between whole and decimal numbers |
| `randoms` | `nextSeed`, `between` and `shuffle` from a seed, so games and simulations can be tested |

- `split` and `join` need only lists, so they can ship now.
- **Wait for `Option` with functions that can fail**, such as `parseInt` and `find`. Shipping them with an `ok` field first would mean
  changing them soon after.
- Document how each function counts text. `length` counts Unicode code points. `displayWidth` counts terminal columns.
- Say what happens at the edges: overflow, negative counts, an empty string, and decimals that don't fit a whole number.

## Stage 2: collections

| Module | First functions | Written as |
| --- | --- | --- |
| `lists` | `sortBy`, `find`, `indexOf`, `any`, `all`, `sum`, `reverse`, `zip`, `distinct`, `groupBy` | Flows over the built-in list functions, plus one block for sorting |
| `options`, `results` | See [milestone 3](03-enum-values.md#option-and-result) | Flows |
| `maps`, `sets` | `get`, `set`, `remove`, `keys`, `has` | See below |

### Maps need a decision

`map<K, V>` can't be a plain Formosa struct over a list, because each lookup would read the whole list.

| Option | Lookup and update | Cost |
| --- | --- | --- |
| Built-in type, copied on each change | Fast lookup, slow update | Building a map of `n` items copies `n` times |
| **Built-in type with a shared tree in the runtime** | Both fast | A Go data structure of a few hundred lines to write and test |
| List of pairs, searched in order | Both slow | None. Enough for a few dozen items |

I recommend the shared tree, with the same rules as lists: values never change, blocks receive an ordinary Go map as a copy, and
JSON uses an object when the keys are strings. **The order of keys must be the same on every run and platform.** Go's own map
order is random, so tests and stored output depend on this. Write a separate plan before starting.

## Checks

- Every function has tests for normal, empty and extreme values, and runs them against its bundled code.
- No function needs a model. Bundled Go is written by hand.
- Rewrite console pong with stage 1. It loses its own random numbers and padding and draws the same frames.
- Rewrite `leaderboard.fz` with stage 2.
- Sorting 100,000 items and building a map of the same size each finish within a second.

## Decisions to confirm

1. **Do map entries keep insertion order or sort by key?** I recommend insertion order, which most people know from JSON and
   scripting languages.
