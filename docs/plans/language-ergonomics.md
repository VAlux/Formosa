# Language ergonomics implementation plan

Building the [focus timer](../../examples/focus-timer/README.md) showed where ordinary Formosa code takes too much
work. This plan fixes those problems in small steps that can each be released alone.

**Status.** Steps 1 to 8 and the final check are done. The focus timer went from 472 lines to 380, needs no model and
draws the same frames. The raw mode bug found at the same time is already fixed, with a regression test in
`TerminalRuntimeSuite`.

**Outcome.** The timer builds without a model, has no hand-written number or text helpers, and draws through
`terminalWrite`. Its tests and proofs still pass.

## Order of work

| Step | Change | Syntax change | Size |
| --- | --- | --- | --- |
| 1 | Show actual and expected values in failed tests | No | S |
| 2 | String escapes and clock fixes | Escapes only | S |
| 3 | `long` and text functions | No | M |
| 4 | Terminal and local time functions | No | M |
| 5 | `formosa build` without a model | No | S |
| 6 | Operators, enum equality and number literals | Yes | L |
| 7 | Struct updates | Yes | M |
| 8 | Statement `if` and multi-line expressions | Yes | M |

Steps 1 to 5 don't depend on each other. Step 7 builds on the typed pass added in step 6.

## 1. Useful test failures

Failed assertions print only the source text. Print both sides for comparisons, for example
`actual "0:59", expected "1:00"`.

- Change the two failure lines in `TestHarnessGenerator.renderTestFunction`. Both values are already in local variables.
- Quote strings so that control characters are visible. Print structs with field names and enums with variant names.
- Limit very long values, and mark where they were shortened.
- **Check.** Failing tests for a string with an escape character, a struct, an enum and an array.

## 2. String escapes and the clock

- In `ParserKit.stringLiteral`, support `\r` and `\uXXXX`. **Report any other unknown escape as an error.** Today
  `"\u001b"` silently becomes plain text. Search the examples, the skill and the standard library for strings that rely on this.
- `TestParser` and `FlowLine` scan quoted text separately, so test escapes there too.
- `nowMs` is documented as monotonic but reads the wall clock. In `runtime/time.go`, return the process start time plus
  the time elapsed since then. Values keep the same scale and can't go backwards.
- **Check.** Parser tests for valid, short and invalid escapes, and a linked program that emits an escape character.

## 3. `long` and text functions

Add `std/foundation/long.fz` with arithmetic, comparison, `min`, `max`, `clampLong`, `intToLong` and `longToInt`.
`longToInt` limits values to the `int` range. All modules share one namespace, so use names such as `addLong`.

Add these to `std/foundation/string.fz`: `intToString`, `longToString`, `repeatString`, `padLeft`, `padRight`,
`joinThree`, `trimString`, `containsString`, `lineCount` and `lineAt`.

- **No model is needed.** Write the Go files under `bundled/blocks/` by hand and list them in `manifest.json`. The bundler
  only calls a provider when a bundled block is missing, so don't run it until every file is present.
- Define padding width as Unicode code points. State clearly that it isn't display width.
- New names can clash with names in existing programs that import `std/foundation.fz`. List them in the changelog.
- **Check.** Run every declared example against its bundled source. Cover `long` overflow and both ends of the `int` range.

## 4. Terminal and local time

- `terminalSize() -> TerminalSize` with `ok`, `rows` and `cols`. Use `stty size`, as the runtime already does for raw mode.
- `formatLocalTime(unixMs: long, layout: string) -> string` with the effect `time.now`, since it reads the local time zone.
  Support a short, documented set of layouts instead of exposing Go's format strings.
- Restore the terminal when the program is stopped by Ctrl-C or a termination signal while raw mode is on.
- **Check.** Extend `TerminalRuntimeSuite` to cover size, the key timeout and a termination signal, comparing terminal settings before and after.

## 5. Build without a model

`formosa build file.fz` links using only cached and bundled blocks. If a block has no implementation, it fails, names each
one and never contacts a provider. It doesn't load provider settings.

- Reuse the lookup and linking code behind `crystallize` in `modules/cli` and leave out the generation step.
- Update the rule in `AGENTS.md` so agents may run `build` but still need permission for `crystallize`.
- **Check.** A test with a provider client that fails if called, for a cached, a bundled and a missing block.

## 6. Operators, enum equality and number literals

```fz
seconds = (max(ms, 0) + 999) / 1000
finished = after != before and seconds == 0
```

**Syntax.** From tightest to loosest: unary `-`, then `* / %`, then `+ -`, then comparisons, then the existing
`not`, `and` and `or`. This matches contracts. Comparisons can't be chained.

**Meaning.**

- Both sides must have the same type. An integer literal takes the type of the other side or of its destination, so `0` fits a
  `long` field. Nothing else is converted automatically.
- Integers wrap, as in contracts. Dividing or taking a remainder by zero gives zero, matching `div` and `mod`.
- `==` and `!=` work on numbers, `bool`, `string` and enums. Ordering works on numbers only. Structs stay out for now.
- `+` doesn't join strings. Text interpolation is left for later because strings such as shell commands already contain `${`.

**Implementation.**

- Add unary and binary nodes to `RawFlowExpr`, `FlowExpr` and `OrderedValue`, and pass them through `FlowNormalizer`,
  `FlowSemanticChecker`, `EffectInferencer`, `CalleeCollector` and the impact fingerprints.
- `EnumResolver` already tracks expression types. Extend it into a general typing pass that also settles literal types.
  Report a type error at its source line instead of during code generation.
- Resolve `a -3` as subtraction, and keep `-3` as a literal. Named arguments use `name=value`, so the parser must not read
  `a == b` as one. `TestParser` splits assertions on comparison operators, so it must respect parentheses.
- Lower comparisons and arithmetic to typed Go. Emit a zero check for division.

**Proofs.** Translate operators directly into the existing contract terms. The solver then knows what they mean, so flows no
longer need assumed helper blocks such as `atMost` and `plus`. This is the largest benefit of the step. In the first version,
`verify` reports `/`, `%` and strings as unsupported.

**Check.**

- Precedence and spacing tests, including `a-1`, `a - 1` and `f(a == b)`.
- Wrapping and zero division give the same result in Go as in the verifier.
- A bounded stock rule written with operators is proven with **no assumptions**. A wrong version gives a counterexample.
- Existing programs produce the same results, and block cache digests don't change.

## 7. Struct updates

```fz
paused = {t with paused: true}
```

- Evaluate the original once, copy it and replace the named fields. Reject unknown and repeated fields.
- Resolve the struct type in the typing pass, then lower to a full struct literal. Go generation then needs no changes.
- `with` is only special inside braces, so existing names keep working.
- **Check.** Nested structs, an enum field, a call as the original and an unchanged source value.

## 8. Statement `if` and multi-line expressions

```fz
if finished:
  saved := logSession(minutes)
```

- Lower `if condition:` with an optional `else:` to the existing statement form of `match` on a Boolean. Mutable updates
  inside a branch must reach the code after it, as they do inside `while`.
- Let an expression continue on the next line inside open parentheses. `SourceReader` already does this for struct and array
  literals. Keep line numbers in errors correct.
- **Check.** Assignments in one branch, both branches and nested loops, plus errors in the second line of an expression.

## For every step

- Update `CAPABILITIES.md`, `README.md`, the Formosa skill and `CHANGELOG.md`.
- For syntax changes, also update the Tree-sitter grammar, its tests and both editors' queries, following the
  [editor guide](../../editors/README.md).
- Run `sbt test` with Go and Z3 on `PATH`. No step needs `crystallize`.
- The functions that operators replace, such as `add` and `eqString`, were removed after step 8.

## Final check

Rewrite the focus timer with the new features. Compare its size, confirm that its frames haven't changed and replace these
workarounds.

| Workaround today | Replaced in step |
| --- | --- |
| Decoding JSON to get an escape character | 2 |
| Generated `elapsedMs` block | 3 |
| `numberText`, `repeat` and `join3` | 3 |
| Shell commands for window size, date and Ctrl-C | 4 |
| Full copies of `Timer` for one changed field | 7 |
| `phaseChanged` and `match` on `case true` | 6, 8 |
| Drawing through `/dev/tty` | Already possible with the raw mode fix |

## Left for later

- **Lists of varying length.** They affect memory, codecs and proofs, so they need their own plan. Building the stock tracker
  first would show what they need.
- **Text interpolation**, generic functions and automatic number conversions.

## Decisions to confirm

1. Should an unknown string escape be an error? The plan says yes, although it could break an existing program.
2. Should dividing by zero give zero? The plan says yes, to match the standard library.
3. Is `{t with paused: true}` the preferred spelling for struct updates?
