---
name: formosa
description: Write, modify, debug, test, and verify Formosa language programs and libraries (.fz). Use for Formosa flows, effects, contracts, assets, standard library calls, and CLI diagnostics.
---

# Write Formosa programs

Work in UTF-8 `.fz` files. Start from the project's entry file and follow its imports. Edit the source, tests and
input assets. Build output lives under `.formosa/`.

## Choose the smallest implementation

- Use a **flow** for explicit computation, branching, iteration and orchestration. Check the
  [standard library](references/stdlib.md) before defining a new operation.
- Isolate I/O in flows calling runtime builtins. Keep testable decisions in pure helpers.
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
the body and named tests after it. Call a file that starts with `@module strings` with its prefix, as in
`strings.length(name)`. Declare helper flows before their callers. Give executable programs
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
[verification guide](references/verification.md) for snapshot and library behavior.

## Check the result

Run commands from the project directory. Substitute the actual entry path for `main.fz`.

The packaged `formosa` includes its own Go and Z3 and uses them even when neither is on `PATH`. Don't look for `go`, `gofmt`
or `z3` first. Run the command, and look into tools only if it reports one missing. Source builds, run through `sbt`, use
the tools on `PATH`.

1. Run `formosa parse main.fz` after editing. Fix the first source diagnostic and recheck imports, indentation,
   calls, effects and output types. Some other type and argument errors only surface during testing or linking.
2. Run `formosa test main.fz` for pure flow tests, including imported project modules even when `Main`
   performs I/O. Look for passed flow names. A successful exit with `no pure flow tests found` means nothing ran.
3. Use `formosa report main.fz` to inspect the guarantees and assumptions reachable from `Main`.
   Add `--json --require-proven Main` for a machine-readable proof requirement. Use `formosa verify main.fz`
   to check all pure flows with postconditions, including unused library flows. Both work offline.
4. Run `formosa build main.fz` to compile the program.
5. `formosa run main.fz 3 7` runs the **last built binary** shared by programs in this directory
   (`.formosa/build/go/main` by default). It never rebuilds. Check that the binary matches the source and
   that its effects are intended before running it.

Report what actually parsed, ran or was proved, and identify any untested behavior. If the CLI is missing,
keep the source usable and state which checks remain.
