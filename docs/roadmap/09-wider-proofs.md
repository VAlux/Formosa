# Milestone 9: wider proofs

Proofs work well where they apply. All 11 contracted flows in console pong are proven without assumptions. This milestone makes
proofs apply to more of an ordinary program.

**Status: not started.** Steps 1 and 2 can start now.

**Needs** nothing for the first steps. Later steps need [generics](02-generics.md) and
[enums with values](03-enum-values.md). [Back to the roadmap](../../ROADMAP.md)

## Limits today

- `/` and `%` are unsupported.
- A contract can describe only a single number, Boolean or enum as the result, not a field of a struct.
- `while`, `for` and lists are rejected. Only an annotated `loop` can be proven.

Library flows such as `clamp` already work in proofs. They need no contract, because the prover reads their bodies.

## Order of work

| Step | Change | What it allows | Size |
| --- | --- | --- | --- |
| 1 | `/` and `%` | Travel times, pages, percentages | S |
| 2 | Fields of the result, such as `@ensures result.score[0] >= game.score[0]` | Rules about whole states | M |
| 3 | Contracts on generic flows, proven for each set of types in use | `largest` returns at least its start value | M |
| 4 | `@invariant` and `@decreases` on `while` and `for` | Loops as people write them | M |
| 5 | Enums with values | A policy that returns `Result` | M |
| 6 | List lengths | `record` never keeps more than ten entries | M |

Steps 1 and 2 need no language changes and can start as soon as someone has time.

## Notes on the steps

- **Division.** Dividing by zero gives zero in Formosa, and results round toward zero. Encode both rules. Division makes 64-bit
  queries slow, so some will time out. Report those as inconclusive.
- **Struct results.** Break the result into its fields, as inputs are handled today. Keep the limits of one level and 256 items.
- **Lists.** Track only the length: `take` gives at most its count, `+` adds, `map` keeps and `filter` never grows. Statements about
  the items stay unsupported.

## Checks

- Each step has a true property that is proven, a false one with a readable counterexample and one that stays unsupported with a
  clear reason.
- Go and the prover give the same result for division, including negative numbers and the smallest `int` divided by -1.
- No existing proof changes its result or becomes noticeably slower.

## Out of scope

Properties of decimals and text, statements about every item of a list, and proofs of the Go compiler or runtime.
