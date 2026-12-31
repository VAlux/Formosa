# Formosa roadmap

Formosa should let people and AI agents change a program and see which of its guarantees still hold. The measure of success
is how much work it takes to make the **thirtieth change** to a program and show that nothing else broke.

A team can already write a policy, prove it, see what a change affects and ship it inside a Go service. The next milestones
make Formosa practical for whole programs. Enums with values come first, because much of the library needs them.

## Milestones

| # | Milestone | Result | Needs | Size | Status |
| --- | --- | --- | --- | --- | --- |
| 2 | [Generic flows and structs](docs/roadmap/02-generics.md) | One `firstOr` or `Pair` for every type | | L | **Done** 2026-12-31, unreleased |
| 3 | [Enums with values](docs/roadmap/03-enum-values.md) | `Option` and `Result`, written in Formosa | 2 | L | Not started, next |
| 4 | Generic blocks | One implementation of a function such as sorting | | M | **Dropped** 2026-12-30. Flows replaced blocks, and sorting is built in as `sortBy` |
| 5 | [Module names](docs/roadmap/05-module-names.md) | `strings.length` can't clash with your own `length` | | M | **Done** 2026-12-30, unreleased |
| 6 | [Core library](docs/roadmap/06-core-library.md) | Numbers, text, lists and maps without copied helpers | Stage 2 needs 2 and 3 | L | In progress. Stage 1 is partly done |
| 7 | [Terminal toolkit](docs/roadmap/07-terminal-toolkit.md) | Shared colors, keys and drawing | Keys need 3 | M | Not started. Styles can start now |
| 8 | [Everyday programs](docs/roadmap/08-everyday-programs.md) | Files, arguments, HTTP and processes without a shell | 3 | L | Not started |
| 9 | [Wider proofs](docs/roadmap/09-wider-proofs.md) | Division, struct results and ordinary loops in proofs | Later steps need 2 and 3 | L | Not started. Can start now |
| 10 | [Maintenance study](docs/roadmap/10-maintenance-study.md) | Evidence that Formosa saves work over 30 changes | | M | Not started. Can start now |

Sizes compare milestones with each other. They aren't time estimates. Milestones keep their numbers.
Milestone 1 is under [Completed](#completed).

### Recommended order

1. **Milestone 3.** With milestone 2, it turns the type system from built-in cases into something the library can use.
2. **Milestone 6, then 7 and 8.** The two toolkits don't depend on each other.

Milestones 9 and 10 run alongside. Start the study before the library grows, so that it can show what the library changes.

### Design choices

| Decision | Reason |
| --- | --- |
| Write types in every signature. Infer them only inside bodies. | Errors stay close to the mistake, and signatures already need types |
| Generate one concrete copy of a generic flow for each set of types | Go generation, proofs and reports keep working on concrete types |
| Infer what a generic flow needs from `T`, and check it at each call. Have no named constraints | Signatures stay short, and there are no type classes to learn |
| Don't add dependent types, higher-kinded types or general subtyping | Contracts already describe values, and these would make errors harder to read |
| Write the library in Formosa. Use a builtin only when a flow can't do the job or would be too slow | Flows can be read, tested and proven. Builtins are trusted |

## Smaller items

These fit between milestones. [Batteries included](docs/plans/batteries-included.md) has the full list of gaps.

- Array updates such as `{score with [i]: value}`.
- `expect` inside loops, and tests over many values.
- Replacing effects in tests, such as the clock, random numbers, keys and files.
- Durable test receipts, so that `report` can show code as `TESTED`.
- Policy exports with struct and list inputs, and a second backend beside Go.
- A [WebAssembly target](TODO.md) for the Go backend. Check which runtime functions can work there before planning it.

## For every milestone

- Update `CAPABILITIES.md`, `README.md`, the Formosa skill and `CHANGELOG.md`. List anything that can break a program.
- For new syntax, also update the Tree-sitter grammar, its tests and both editors, following the
  [editor guide](editors/README.md).
- Prove on a real program that the milestone helped. Rewrite an example and compare it with the version before.
- Run `sbt test` with Go and Z3 on `PATH`.

## Completed

| Milestone | What it gives | See it |
| --- | --- | --- |
| Make guarantees visible | A report of what is proven, tested or assumed for each function, for people and CI | [Clamp example](examples/verified-clamp.fz) |
| Verify a real business rule | Enums, exhaustive matching and proofs of a flight policy, with the effort measured | [Flight checks](examples/flight-control-system/verification.md) |
| Explain the impact of a change | An offline preview of what an edit affects | [README](README.md#preview-the-impact-of-an-edit) |
| Export a policy | A Go package that a service can import, with replaceable code | [Export walkthrough](examples/flight-control-system/verification.md#export-swap-and-restore) |
| 1. [Complete type checker](docs/roadmap/01-type-checker.md) | Every type mistake reported at its line, bindings with a written type, and declarations in any order. Done 2026-12-28, unreleased | [Typing rules](CAPABILITIES.md#types) |
| 2. [Generic flows and structs](docs/roadmap/02-generics.md) | One definition for many types, with types found at the call, and functions as flow inputs. Done 2026-12-31, unreleased | [Type parameters](CAPABILITIES.md#type-parameters-and-functions-as-inputs) |
| 5. [Module names](docs/roadmap/05-module-names.md) | `strings.length` can't clash with your own `length`, and files can hide helpers. Done 2026-12-30, unreleased | [Module rules](CAPABILITIES.md#modules) |

Work outside the milestones added operators, text interpolation, constants, struct updates, `for` loops, lists, typed HTML
templates and builds straight from source. The [changelog](CHANGELOG.md) has the details.

**What a proof covers.** A passing test covers one example. A proven flow keeps its stated contract for every input it allows.
Replacement code in an export is assumed, not proven. Generating Go, compiling it and running it remain trusted. See
[current capabilities](CAPABILITIES.md) for the exact boundary.
