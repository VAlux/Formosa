# Formosa roadmap

Formosa should let people and AI agents maintain executable specifications while the compiler manages replaceable
implementations. The measure of success is how much work it takes to make the **thirtieth change** to a program and
show that its other guarantees still hold.

The [earlier milestones](#completed) are done, so a team can write a policy, prove it, see what a change affects and ship it inside a
Go service. The next ones make Formosa practical for whole programs. The first of them, a checker that never guesses, is
done too. Generic types build on it, and the library needs generic types.

## Milestones

| # | Milestone | Result | Needs | Size | Status |
| --- | --- | --- | --- | --- | --- |
| 1 | [Complete type checker](docs/roadmap/01-type-checker.md) | `parse` reports every type error, at its line | | L | **Done** 2026-12-28, unreleased |
| 2 | [Generic flows and structs](docs/roadmap/02-generics.md) | One `firstOr` or `Pair` for every type | 1 | L | Next |
| 3 | [Enums with values](docs/roadmap/03-enum-values.md) | `Option` and `Result`, written in Formosa | 1, 2 | L | Planned |
| 4 | [Generic blocks](docs/roadmap/04-generic-blocks.md) | One implementation of a function such as sorting | 2 | M | Planned |
| 5 | [Module names](docs/roadmap/05-module-names.md) | `strings.length` can't clash with your own `length` | 1 | M | **Done** 2026-12-30, unreleased |
| 6 | [Core library](docs/roadmap/06-core-library.md) | Numbers, text, lists and maps without copied helpers | 5, later 2 to 4 | L | Planned |
| 7 | [Terminal toolkit](docs/roadmap/07-terminal-toolkit.md) | Shared colors, keys and drawing | 3, 5 | M | Planned |
| 8 | [Everyday programs](docs/roadmap/08-everyday-programs.md) | Files, arguments, HTTP and processes without a shell | 3, 5 | L | Planned |
| 9 | [Wider proofs](docs/roadmap/09-wider-proofs.md) | Library functions and struct results in proofs | 1, later 2 and 3 | L | Planned |
| 10 | [Maintenance study](docs/roadmap/10-maintenance-study.md) | Evidence that Formosa saves work over 30 changes | | M | Can start now |

Sizes compare milestones with each other. They aren't time estimates.

### Recommended order

1. **Milestone 1.** Done. Every other language change depends on it.
2. **Milestone 5.** Done. New library functions go into named modules, so they can't break programs.
3. **Milestones 2, 3 and 4.** Milestone 2 is next. Together they turn the type system from built-in cases into something the library can use.
4. **Milestone 6, then 7 and 8.** The two toolkits don't depend on each other.

Milestones 9 and 10 run alongside. Start the study before the library grows, so that it can show what the library changes.

### Design choices

| Decision | Reason |
| --- | --- |
| Write types in every signature. Infer them only inside bodies. | Errors stay close to the mistake, and signatures already need types |
| Generate one concrete copy of a generic flow for each set of types | Go generation, proofs and reports keep working on concrete types |
| Offer a small, fixed set of constraints such as `T: Ordered` | Covers sorting and arithmetic without user-defined type classes |
| Don't add dependent types, higher-kinded types or general subtyping | Contracts already describe values, and these would make errors harder to read |
| Keep stored blocks valid | A language change must not make people generate or review unchanged blocks again |

## Smaller items

These fit between milestones. [Batteries included](docs/plans/batteries-included.md) has the full list of gaps.

- Array updates such as `{score with [i]: value}`.
- `expect` inside loops, and tests over many values.
- Replacing effects in tests, such as the clock, random numbers, keys and files.
- Durable test receipts, so that `report` can show code as `TESTED`.
- More Go imports for blocks, such as `sort` and `regexp`. This makes every stored block out of date once, so combine it with
  another change that does the same.
- A command that removes old stored code.
- Policy exports with struct and list inputs, and a second backend beside Go.
- A [WebAssembly target](TODO.md) for the Go backend. Check which runtime functions can work there before planning it.

## For every milestone

- Update `CAPABILITIES.md`, `README.md`, the Formosa skill and `CHANGELOG.md`. List anything that can break a program.
- For new syntax, also update the Tree-sitter grammar, its tests and both editors, following the
  [editor guide](editors/README.md).
- Prove on a real program that the milestone helped. Rewrite an example and compare it with the version before.
- Run `sbt test` with Go and Z3 on `PATH`. No milestone needs `crystallize`. Write bundled blocks by hand and check them with
  their tests.

## Completed

| Milestone | What it gives | See it |
| --- | --- | --- |
| Make guarantees visible | A report of what is proven, tested or assumed for each function, for people and CI | [Clamp example](examples/verified-clamp.fz) |
| Verify a real business rule | Enums, exhaustive matching and proofs of a flight policy, with the effort measured | [Flight checks](examples/flight-control-system/verification.md) |
| Explain the impact of a change | An offline preview of what an edit affects | [README](README.md#preview-the-impact-of-an-edit) |
| Replace one implementation at a time | A policy exported as a Go package, with swappable code | [Export walkthrough](examples/flight-control-system/verification.md#export-swap-and-restore) |
| Complete type checker | Every type mistake reported at its line, bindings with a written type, and declarations in any order | [Typing rules](CAPABILITIES.md#types) |

Work outside the milestones added operators, text interpolation, constants, struct updates, `for` loops, lists,
`formosa build` and `formosa implement`. The [changelog](CHANGELOG.md) has the details.

**What a proof covers.** A passing test covers one example. A flow proof can depend on assumptions about the blocks it calls.
A proven block covers its stated contract. Generating Go, compiling it and running it remain trusted. See
[current capabilities](CAPABILITIES.md) for the exact boundary.
