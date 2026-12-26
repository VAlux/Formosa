---
name: formosa
description: Write, modify, debug, test, and verify Formosa language programs and libraries (.fz). Use for Formosa blocks, flows, effects, contracts, assets, standard library calls, and CLI diagnostics.
---

# Write Formosa programs

Work in UTF-8 `.fz` files. Start from the project's entry file and follow its imports. Edit the source, tests and
input assets. Formosa keeps block implementations and build artifacts under `.formosa/`.
Don't edit files there. Supply block code with `formosa implement`.

## Choose the smallest implementation

- Use a **flow** for explicit computation, branching, iteration and orchestration. Check the
  [standard library](references/stdlib.md) before defining a new operation. Bundled functions and flow logic
  let you write and test useful programs without a model.
- Use a **block** for a missing pure operation. Give it a typed signature, precise natural-language behavior
  and distinguishing examples. Write its Go yourself with `formosa implement`, or let a
  configured model generate it. Specify edge cases in the body too.
- Isolate I/O in a thin flow such as `Main`. Import runtime **builtins** for supported effects. Use an **effect**
  for a custom generated action returning `unit`. Put testable decisions in pure helpers.
- Read [language and tests](references/language.md) for declarations, structs, arrays, lists, control flow,
  interpolation, effects and test syntax. Read [web and JSON](references/web.md) for codecs, HTTP and browser
  assets, or [verification](references/verification.md) for contracts, induction and proof diagnostics.

## Start with a runnable shape

```fz
flow Main(items: int, price: int) -> total: int
  total = if items > 0 then items * price else 0

  test three items
    expect Main(3, 7) == 21

  test empty order
    expect Main(0, 7) == 0
```

Start declarations in column one. Indent by **two spaces** per level. Put imports first, metadata before
the body and named tests after it. Declare helper flows before their callers. Give executable programs
one `flow Main` with scalar CLI inputs. Assign the named output in each value-producing flow.
Use `-> unit` for actions. Write calls in parameter order. Use operators for arithmetic and comparisons,
such as `(a + 1) * b` and `a >= b`. Both sides need the same type.

## Embed a policy

To use a pure flow from an existing Go service, see the [export workflow](references/verification.md#export-one-policy).
Keep the contract and examples in Formosa. Check the exported directory in release CI.

## Preview changes

When a comparison is useful, save a baseline with `formosa snapshot main.fz` before editing. Keep an
existing review baseline until the change is accepted. After editing, run `formosa impact main.fz`.
Use `--json` for dependency paths and `--recheck` for current proof results. Inspect the
[verification guide](references/verification.md) for cache and library behavior.

## Check the result

Run commands from the project directory. Substitute the actual entry path for `main.fz`.

The packaged `formosa` includes its own Go and Z3 and uses them even when neither is on `PATH`. Don't look for `go`, `gofmt`
or `z3` first. Run the command, and look into tools only if it reports one missing. Source builds, run through `sbt`, use
the tools on `PATH`.

1. Run `formosa parse main.fz` after editing. Fix the first source diagnostic and recheck imports, indentation,
   calls, effects and output types. Some other type and argument errors only surface during testing or linking.
2. Run `formosa test main.fz` for pure flow tests, including those in imported modules even when `Main`
   performs I/O. Look for passed flow names. A successful exit with `no pure flow tests found` means nothing ran.
   Block tests run when a block is implemented or generated. If a dependency is still fluid (no cached or bundled implementation),
   report which implementation is missing. Keep the test.
3. Use `formosa report main.fz` to inspect the guarantees and assumptions reachable from `Main`.
   Add `--json --require-proven Main` for a machine-readable proof requirement. Use `formosa verify main.fz`
   to check all pure flows with postconditions, including unused library flows. Both work offline.
4. `formosa implement main.fz --json` lists the blocks that still need code, with the exact Go signature, allowed imports
   and tests. Write one file per block with a single top-level function, then run
   `formosa implement main.fz name=name.go --json`. It runs the block tests and never calls a model. Fix rejected files from
   the reported actual and expected values. Keep the tests unless the requirement was wrong. Prefer this to crystallizing.
5. `formosa build main.fz` builds the executable from bundled and cached blocks. It never calls a model and names
   any block that still needs an implementation.
6. `formosa crystallize main.fz` has a configured model write missing blocks. Use it only when the user wants that.
   It builds the executable and can send source specifications and tests to the configured provider. Check project permissions before building. In the Formosa compiler repository, run it only when
   the user explicitly requests that exact command in the current turn. Respect the same boundary for builds
   through wrappers. Provider settings live in `.formosa/config.yaml` and can use `OPENAI_BASE_URL`,
   `OPENAI_MODEL` and `OPENAI_API_KEY`. Keep secrets out of prompts, tests and output.
7. `formosa run main.fz 3 7` runs the **last built binary** shared by programs in this directory
   (`.formosa/build/go/main` by default). It never rebuilds. Check that the binary matches the source and
   that its effects are intended before running it.

Report what actually parsed, ran or was proved, and identify any untested behavior. If the CLI is missing,
keep the source usable and state which checks remain.
