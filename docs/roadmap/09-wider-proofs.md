# Milestone 9: wider proofs

Proofs work well where they apply. All 10 contracted flows in console pong were proven at the first attempt. This milestone
makes them apply to more of an ordinary program.

**Needs** [milestone 1](01-type-checker.md) for the shared types. Later steps need [generics](02-generics.md) and
[enums with values](03-enum-values.md). [Back to the roadmap](../../ROADMAP.md)

## Limits today

- Library functions such as `clamp` have no contract, so a proof can't use them. Pong has its own copy with one.
- `/` and `%` are unsupported.
- A contract can describe only a single number, Boolean or enum as the result, not a field of a struct.
- `while`, `for` and lists are rejected. Only an annotated `loop` can be proven.

## Order of work

| Step | Change | What it allows | Size |
| --- | --- | --- | --- |
| 1 | Contracts and stored proofs for `abs`, `min`, `max`, `clamp` and `between` | Proofs can call the library. Pong loses its own `within` | S |
| 2 | `/` and `%` | Travel times, pages, percentages | S |
| 3 | Fields of the result, such as `@ensures result.score[0] >= game.score[0]` | Rules about whole states | M |
| 4 | Contracts on generic flows, proven for each set of types in use | `largest` returns at least its start value | M |
| 5 | `@invariant` and `@decreases` on `while` and `for` | Loops as people write them | M |
| 6 | Enums with values | A policy that returns `Result` | M |
| 7 | List lengths | `record` never keeps more than ten entries | M |

Steps 1 to 3 need no language changes and can start as soon as someone has time. Step 1 has the best return.

## Notes on the steps

- **Library proofs.** Ship each proof with the library and check it again with Z3, exactly as for local blocks. A bundled file must
  not count as proven only because it came with Formosa. Contracts aren't part of a block's digest, so adding them invalidates
  nothing.
- **Division.** Dividing by zero gives zero in Formosa, and results round toward zero. Encode both rules. Division makes 64-bit
  queries slow, so some will time out. Report those as inconclusive.
- **Struct results.** Break the result into its fields, as inputs are handled today. Keep the limits of one level and 256 items.
- **Lists.** Track only the length: `take` gives at most its count, `+` adds, `map` keeps and `filter` never grows. Statements about
  the items stay unsupported.

## Checks

- Each step has a true property that is proven, a false one with a readable counterexample and one that stays unsupported with a
  clear reason.
- Go and the prover give the same result for division, including negative numbers and the smallest `int` divided by -1.
- Step 1 removes `within` from pong. All of its proofs still pass with no assumptions.
- No existing proof changes its result or becomes noticeably slower.

## Out of scope

Properties of decimals and text, statements about every item of a list, and proofs of the Go compiler or runtime.
