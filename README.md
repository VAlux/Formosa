<h1 align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="design/logos/formosa-magpie-glide-dark.png">
    <img src="design/logos/formosa-magpie-glide.png" alt="Formosa" width="480">
  </picture>
</h1>

Formosa compiles typed, plain-text programs into native executables. Write logic in flows, declare effects and check behavior with executable tests and optional formal proofs.

For `.fz` syntax highlighting, see [Zed and Neovim setup](editors/README.md).

## Install on Apple Silicon

The macOS arm64 package requires macOS 13.3 or later. It includes the native compiler, a private Go SDK and Z3. You can run the quickstart and verify flows without installing additional tools.

```sh
curl -fsSL https://github.com/VAlux/Formosa/releases/latest/download/install.sh | sh
```

The [installer](scripts/install.sh) checks the archive’s SHA-256, installs under `~/.local/share/formosa` and links `~/.local/bin/formosa`. Run the same command to upgrade and `formosa --version` to check which version you have. If your shell can’t find `formosa`, run this line and add it to `~/.zshrc` for future terminals.

```sh
export PATH="$HOME/.local/bin:$PATH"
```

For a manual install, extract the [release archive](https://github.com/VAlux/Formosa/releases/latest) and add its `formosa/bin` directory to your `PATH`. Keep `toolchains` alongside `bin`. For other platforms, see [building from source](#working-on-formosa).

## Install the agent skill

Formosa comes with a [skill](skills/formosa/SKILL.md) that teaches coding agents the language, standard library, tests,
contracts and web assets. [Install Formosa](#install-on-apple-silicon) first, then paste the command for your agent into
a terminal. You can run it from any folder, and missing folders are created for you.

**Claude Code**

```sh
formosa install-skill ~/.claude/skills
```

**Codex**

```sh
formosa install-skill ~/.agents/skills
```

If you use both, run both commands. The skill is then available in all your projects.

Start a new agent session and paste this to try it.

```text
Use the Formosa skill to write a program that sums the integers from 1 through n.
Include zero and negative tests and run the checks.
```

### Share the skill with a project

To give everyone working on a project the skill, run the command from the project's root folder and commit the new files.

```sh
# Claude Code
formosa install-skill .claude/skills

# Codex
formosa install-skill .agents/skills
```

### Update the skill

After upgrading Formosa, run the same command again with `--force`. This replaces the bundled skill files, including any
edits you made to them, and leaves your other files alone. For example, for Claude Code, run this command.

```sh
formosa install-skill ~/.claude/skills --force
```

For another agent, pass the folder where it looks for skills. The command adds a `formosa` folder there, works offline
and doesn't change agent settings.

## Quickstart

### 1. Write your first program

Save this as `first.fz` in a new directory and open a terminal there.

```fz
flow Main(a: int, b: int) -> total: int
  total = a + b

  test adds two numbers
    expect Main(40, 2) == 42
```

- `flow Main` is where the program starts. It takes two integers, `a` and `b`.
- `-> total: int` names the output. Assigning to `total` sets the value the program prints.
- `test` gives an example the compiler can check.

### 2. Run the test

```sh
formosa test first.fz
```

The first test can take a few seconds while Go builds its local cache. Look for this line near the end of the output.

```text
[test] ✓ flow 'Main' tests passed
```

### 3. Build and run

```sh
formosa build first.fz
formosa run first.fz 40 2
```

The program prints **42**. Try different numbers in the last command.

`build` compiles the source into a native executable. `run` starts the last executable you built. **Build again after editing the source.**

## Effects

Use a flow for both calculations and actions. Formosa infers the union of the effects of all calls,
including nested expressions, branches and other flows. An optional `@effects` declaration must match
that set exactly. Adding a new kind of I/O to a helper changes its callers' inferred effects.

```fz
@import std/runtime/terminal.fz

flow announce(count: int) -> unit
  @effects terminal.write
  printLine(f"{count} items")

flow Main(count: int) -> unit
  announce(count)
```

Here both flows have the `terminal.write` effect. A flow may return a value while performing I/O.
Keep contracts and executable tests on pure flows. Isolate I/O in callers.

## Verify a flow

Use `formosa verify` to check whether a pure flow meets its guarantees for every input that satisfies its preconditions. The Apple Silicon package includes Z3, so you can verify local files offline without Go, model configuration, API keys or generated artifacts.

Source builds use `z3` on `PATH`. On macOS you can install it with `brew install z3`. Set `FORMOSA_Z3_PATH` to an executable path to override the solver in either build.

In [verified-clamp.fz](examples/verified-clamp.fz), Formosa checks the implementation of `clamp` and proves that `Main` returns a value between 0 and 100.

```sh
formosa verify examples/verified-clamp.fz
formosa verify examples/verified-composition.fz --flow Main --timeout 30
```

By default the command checks all flows with `@ensures` in the resolved program, including imports. Use `--flow` to select one such flow and its dependencies. The timeout defaults to 10 seconds per solver query. The command exits with code 1 if it finds a counterexample, cannot finish a proof, encounters unsupported code or has no valid target.

Contracts support `int`, `long`, `bool`, parentheses, `+`, `-`, `*`, comparisons, `and`, `or`, `not` and `implies`. Integers wrap at 32 or 64 bits. [verification-overflow.fz](examples/verification-overflow.fz) demonstrates why adding one can make a number smaller. [verification-precondition.fz](examples/verification-precondition.fz) passes a potentially negative upper bound to `clamp`. Both examples intentionally fail.

```sh
formosa verify examples/verification-overflow.fz
formosa verify examples/verification-precondition.fz
```

The first reports `x = 2147483647` and `result = -2147483648`. Add `@requires x < 2147483647` to its flow to exclude overflow. In the second, add `@requires limit >= 0` to the flow to establish the callee precondition.

Flow bodies use the same arithmetic, comparison and Boolean operators, plus `/` and `%`, as in `next = stock + incoming`. `implies` is only for contracts. The verifier knows what the operators mean, so they add no assumptions. It can't yet check `/` and `%`. Both sides need the same type, and dividing by zero gives zero.

### Verify a finite policy

The [flight lifecycle](examples/flight-control-system/domain.fz) defines seven allowed moves across
six statuses. The table is executable. The four clauses above it check separate business requirements.

```fz
enum FlightStatus
  Scheduled
  Delayed
  Departed
  InAir
  Landed
  Cancelled

flow canTransition(fromStatus: FlightStatus, toStatus: FlightStatus) -> allowed: bool
  @ensures fromStatus == FlightStatus.Cancelled implies not result
  @ensures fromStatus == FlightStatus.Landed implies not result
  @ensures fromStatus == FlightStatus.Scheduled and toStatus == FlightStatus.Delayed implies result
  @ensures fromStatus == toStatus implies not result

  allowed =
    fromStatus match
      case Scheduled: toStatus in {Delayed, Departed, Cancelled}
      case Delayed: toStatus in {Departed, Cancelled}
      case Departed: toStatus in {InAir}
      case InAir: toStatus in {Landed}
      case Landed: false
      case Cancelled: false
```

An enum match must cover every variant once, without a `default`. Add a status and the parser
identifies the missing case. Inside a case pattern or membership list, use short variant names.
Elsewhere qualify them, as in `FlightStatus.Delayed`. Flow contracts also accept `in`, `==` and
`!=` for values of the same enum. The compiler rejects arithmetic and ordering on enum values.

```sh
formosa verify examples/flight-control-system/domain.fz --flow canTransition
formosa report examples/flight-control-system/main.fz --require-proven canTransition --json
formosa test examples/flight-control-system/api.fz
```

The first two commands use Z3 offline. The third runs Go tests for the policy, status decoding
and request handling. The HTTP interface still accepts strings. Unknown values deny the request.

Try changing the last row to `case Cancelled: toStatus in {Departed}`. Verification exits 1 at
the first postcondition and reports the offending pair.

```text
fromStatus = FlightStatus.Cancelled
toStatus = FlightStatus.Departed
result = true
```

The proof covers all 36 input pairs **for the stated properties**. Adding a move from Delayed
to InAir satisfies all four clauses. An independent [Go execution test](modules/backend-go/src/test/scala/TestRunnerSuite.scala)
checks the complete matrix and catches that change. See the [case study](examples/flight-control-system/verification.md)
for measurements and the boundary between proofs and tests.

The same features support [permissions across two enums](examples/verified-permissions.fz)
and [integer approval limits by role](examples/verified-approval-limits.fz).

### Prove termination and safe array reads

In [verified-induction.fz](examples/verified-induction.fz), `countdown` calls itself with a smaller argument. Its `@decreases n` clause lets the verifier use the contract of a recursive call once it has checked the preconditions and proved that the new measure is nonnegative and strictly smaller. The proof covers every input allowed by the preconditions. It depends on no block assumptions. It gives no bound on the stack consumed by compiled code.

The same example uses `@invariant i >= 0`, `@invariant i <= n` and `@decreases i` on a loop. Formosa checks the invariants on entry, assumes them for an arbitrary iteration, and checks their preservation and the decrease on every reachable `recur`. Each reachable `yield` must establish the flow's postconditions. This first version supports a final loop assigned to the flow output, with scalar bindings initialized from inputs or literals.

Flow contracts can refer to a struct field such as `point.x` or a fixed array element such as `values[0]`. Executable reads such as `values[i]` require a proof that `0 <= i` and `i < size`. See [verified-projections.fz](examples/verified-projections.fz) for both examples.

```sh
formosa verify examples/verified-induction.fz
formosa verify examples/verified-projections.fz
```

### Supply an explicit proof with AnTT (experimental)

Place `@proof NAME` directly after a flow's `@ensures` to require an explicit proof. Formosa generates the statement from the typed flow and its assumptions. The [proof file](examples/verified-explicit.proof) supplies a term such as `rightIdentity = addZero v0`. This applies a lemma proved by induction over word bits. [The example](examples/verified-explicit.fz) checks the same lemma at 32 and 64 bits. Z3 handles the remaining automatic checks. A missing or rejected proof fails verification.

From the repository root, with rustup, stable Rust and a C compiler available, build the pinned external tools once. The native distribution includes the proof library. The external checker is optional and runs only with `--proofs`.

```sh
./scripts/prepare-antt.sh
export FORMOSA_ANTT_HOME="$PWD/target/antt"
formosa verify examples/verified-explicit.fz --proofs examples/verified-explicit.proof
```

For a source build use `sbt "run verify examples/verified-explicit.fz --proofs examples/verified-explicit.proof"`. See the [proof guide](modules/verifier-antt/README.md) for available terms, platform differences and the trust boundary.

## Embed one policy in a Go service

Export a pure flow directly from a library. Formosa builds the package and runs its named
examples before writing the output. Go is the first backend that supports `export`.

```sh
cd examples/flight-control-system
formosa export domain.fz --backend go --flow canTransition --name policy --out go-service/policy
formosa report domain.fz --export go-service/policy --require-proven canTransition
```

Import the generated package from the host module and call its typed wrapper.

```go
allowed, err := policy.CanTransition(policy.FlightStatusScheduled, policy.FlightStatusDelayed)
```

The wrapper rejects out-of-domain enum values. Supported ports are `bool`, `int`, `long` and
enums. Pick a pure flow other than `Main` with postconditions and no preconditions.

Add `--replace canTransition=manual/transition.go` to the export command to swap implementations.
The Go file must belong to the selected package and provide the matching private function. Its
name is the callable's name, with a `formosa_` prefix if that name starts with a capital letter or
is reserved in Go (`formosa_Pick` for `Pick`).
Only export code you trust. Building and testing runs supplied code. Use a dedicated output
directory and keep host files outside it. Formosa refuses to overwrite modified or unmanaged files.

For release CI, use **`report --export DIR`**. Plain `report` checks the source application.
A replacement can pass every example and still be `ASSUMED`. A caller relying on it becomes
`CONDITIONAL`. Archive the whole directory, including `formosa.lock.json` and any `_formosa/`
evidence. Restore with `formosa export domain.fz --from saved-policy --out go-service/policy`
and rerun the report.

## Preview the impact of an edit

Before editing, save the current program from the project root. Run the comparison from the same root
after editing. A snapshot covers imports and file-backed assets.

```sh
formosa snapshot examples/flight-control-system/main.fz
# Edit the flight policy or UI.
formosa impact examples/flight-control-system/main.fz
formosa impact examples/flight-control-system/main.fz --recheck
```

Adding `Boarding` to `FlightStatus` expands the input space from 36 to 49 pairs. Even before the
match has a Boarding case, the preview can trace the edit to `canTransition`, its callers and API
tests. Changing the text of `appHeader` reaches shared response code through `renderIndexBody`.
See the [flight demonstration](examples/flight-control-system/verification.md#preview-changes).

- **Review** follows dependencies from a change to its consumers. **Tests** lists named examples to
  inspect or rerun. The preview never executes them.
- **Relink** indicates whether a change affects reachable executable code.
- **Proofs** identifies affected obligations conservatively. Add `--recheck` for actual results on all
  reachable guarantees. A library without `Main` checks its contracted flows and has no executable
  prediction. Use `--timeout 30` or `--proofs FILE` with `--recheck` as for `report`.

The default baseline is per entry under `.formosa/snapshots/`. Running `snapshot` again replaces it
atomically after successful analysis. For CI, use `formosa snapshot main.fz --output baseline.json`
and `formosa impact main.fz --baseline baseline.json --json` with matching project-relative paths.
Keep the snapshot as a comparison artifact. It contains names, relative locations, fingerprints and
dependency metadata. It cannot restore source or supply proof evidence.

The default preview needs no solver. The JSON output has `changes`, `review`, `tests`,
`proofs`, `relink`, `verification`, `diagnostics` and `summary`. Follow each finding's
`path` from cause to consumer. A null `verification` means no recheck ran. Check `complete` before
using predictions. Invalid input, missing or incompatible baselines and failed or inconclusive checks
exit with status 1. An edit that needs review can still exit successfully.

## Inspect guarantees and enforce them in CI

Run `formosa report` to see which guarantees hold for the program reachable from `Main`.
The inventory includes compiler-generated callables and references between assets.
It excludes unused declarations and calls made only by tests. For a library without `Main`, use
[`formosa verify`](#verify-a-flow).

```sh
formosa report examples/verified-clamp.fz
formosa report examples/verified-clamp.fz --json
formosa report examples/verified-clamp.fz --require-proven Main
formosa report examples/verified-clamp.fz --require-proven Main --require-proven clamp --json
```

The verifier checks both flow bodies. Both must be proven for this command to succeed.

| Status | What it establishes |
|---|---|
| `PROVEN` | All obligations hold under the stated preconditions. |
| `CONDITIONAL` | The proof relies on an assumed contract of an exported replacement. |
| `ASSUMED` | A replacement implementation lies outside the proof. |
| `TESTED` | Matching evidence confirms tests only. |
| `TRUSTED` | The runtime or compiler supplies this implementation. |
| `UNCHECKED` | No applicable proof or confirmed tests establish a guarantee. |
| `FAILED` | A counterexample or inconsistent contract refutes an obligation. |
| `INCONCLUSIVE` | Unsupported behavior, a failed dependency, a timeout or a checker error prevented verification. |

Use `--timeout seconds` for the per-query deadline (default 10) and `--proofs FILE` for explicit proofs.
The proof covers the supported formal semantics and contracts. IR lowering, Go compilation and runtime
behavior remain trusted. The report cannot certify an existing binary.

**CI** gets exit code 1 for any failed or inconclusive verification, invalid input or execution error.
Otherwise the report exits 0, even with assumptions or unchecked code. Each `--require-proven NAME`
adds a condition for success. Every named callable must be reachable and `PROVEN`. An unrelated
unchecked callable does not fail this check. The report retains all results when a requirement fails.

### JSON report

`--json` writes one document to stdout, including on failure.

| Field | Contents |
|---|---|
| `program` | The supplied source path, or an empty string if argument parsing failed. |
| `summary` | The `reachable` count and counts keyed by lowercase status. |
| `callables` | `Main` first, then names in sorted order. Each entry includes its signature, source, effects, dependencies, origin, status, assumptions, properties, proof and tests. Code swapped in with `--replace` has origin `replacement`. |
| `trustedInfrastructure` | Components outside the proof. |
| `diagnostics` | Errors with their domain, message, source and details. |
| `requirements` | One entry per requested name, with `satisfied` and a failure `reason` when applicable. |
| `export` | The release checked with `--export DIR`, otherwise `null`. |
| `success` | True exactly when the command exits 0. |

Each property includes its `kind`, `description`, `outcome` and source location (`path`, `line`, `column`).
Read proven properties in the context of that callable's preconditions and assumptions. Skipped goals
are `unchecked`. A `counterexample` maps observed names to strings so signed 64-bit values remain exact.
For [the overflow example](examples/verification-overflow.fz), the map includes
`{"result":"-2147483648","x":"2147483647"}`.

With `report --export DIR --json`, the `export` object has `backend`,
`root`, `name`, `digest` and nullable `replaced`. The selected root appears first. Confirmed
examples refer to the export run. A replacement has origin `replacement`. The digest identifies
the released source files, target and exporter versions. If the bundle cannot be validated, the
command exits 1 with diagnostics and `export` is `null`.

## Language at a glance

Use UTF-8 `.fz` files. Start declarations in the first column and indent each level with **two spaces**. Put imports before declarations and tests after the body.

| To do this | Use | Example |
| --- | --- | --- |
| Write a pure function | `flow` with a typed body and tests | [Calculator](examples/calculator.fz) |
| Compute and connect functions | `flow` with operators, calls and local bindings | [Calorie goal](examples/calorie-goal.fz) |
| Build text from values | `f"{won} won of {played}"` or `+` | [Console pong results](examples/console-pong/record.fz) |
| Name a fixed value | `const Limit = 28000` | [Console pong rules](examples/console-pong/rules.fz) |
| Group related fields | `struct` with typed fields | [Focus timer state](examples/focus-timer/timer.fz) |
| Repeat work | `var`, `while` and `:=` | [Focus timer loop](examples/focus-timer/main.fz) |
| Count through numbers | `for x in 0..10:` | [Console pong court](examples/console-pong/view.fz) |
| Write a helper for every type | `flow firstOr<T>(items: list<T>, fallback: T) -> item: T` | [Leaderboard](examples/leaderboard.fz) |
| Keep any number of values | `list<int>` with `map`, `filter`, `fold`, `sortBy` and `for x in xs:` | [Leaderboard](examples/leaderboard.fz) |
| Read input or print text | Import terminal functions | [Focus timer](examples/focus-timer/main.fz) |
| Describe a side effect | `flow` with inferred or declared `@effects` | [Console snake](examples/console-snake.fz) |
| Split a program into files | `@import` with a relative path | [Grade calculator](examples/grades.fz) |
| Give a file its own names | `@module timers`, then `timers.start(plan)` | [Focus timer rules](examples/focus-timer/timer.fz) |
| Build pages from values | `asset` templates, which escape text and return `html` | [Todo list](examples/http-todo.fz) |
| Serve HTML, CSS and JavaScript | `@asset` for files or `static asset` for literal text | [Flight control UI](examples/flight-control-system/ui.fz) |

**Comments.** Use standalone `//` lines in code. Inside a literal asset, those lines become part of the content.

**Types.** Use `int`, `long`, `float`, `double`, `bool` and `string` for scalar values. Use `bytes` for binary data, `[int: 4]` for an array of four integers, `list<int>` for a list of any length, `html` for finished markup and `unit` for no return value. Pass scalar arguments to `Main` in declaration order.

Formosa works out the type of a local value. Write it yourself where the value alone doesn't show it, such as an empty list or a struct whose fields fit several structs.

```fz
names: list<string> = []
var total: long = 0
corner: Point = {x: 0, y: 0}
```

`parse` checks every flow and test, including those that `Main` doesn't use. Number types never convert on their own, so use `intToLong` or `longToInt`. Flows and structs can use ones declared later in the file.

**Constants.** Write `const Limit = 28000` at the top level to name a number, string, `true` or `false`. Use the name in flows, contracts and tests, also from files that import it. A number takes the type it needs, just like a literal.

**Modules.** Start a file with `@module timers` to keep its names apart from yours. Files that import it write the prefix, and the file itself doesn't.

```fz
@import std/strings.fz
@import timer.fz

flow title(name: string, timer: timers.Timer) -> s: string
  s = if strings.length(name) <= 20 then name else "Focus"
```

Write `private flow` for a helper that only its own file can use. Files without `@module` share one namespace, so each name can exist only once.

**Text.** Join strings with `+`, or write `f"{won} won of {played}"` to put values into text. Braces accept any expression that gives a number, `bool` or `string`. Write `{{` and `}}` for literal braces. Strings without the `f` stay as written.

**Generic flows and structs.** Give a flow or struct type parameters to use it with many types. A flow can also take a function.

```fz
flow count<T>(items: list<T>, wanted: (T) -> bool) -> total: int
  total = items.filter(x => wanted(x)).length
```

`count(scores, x => x > 10)` works for any list. Formosa finds the types itself, and reports a call whose type lacks an operator
that the flow uses.

**Struct updates.** Write `{timer with paused: true}` to copy a struct and replace the named fields. The original value stays the same.

**Ranges.** Write `for x in 0..10:` to run the lines below it for 0 to 9. The upper bound is excluded, and both bounds are `int` or `long`. Update variables declared with `var` inside the loop. Write `for _ in 0..3:` when you don't need the number.

**Lists.** Write `list<int>[1, 2]` for a list, or just `[1, 2]` where a list is expected. An empty list needs its type unless the context gives it. Lists never change. Each operation returns a new one.

| To do this | Write |
| --- | --- |
| Add an item or join lists | `scores + [n]`, `first + second` |
| Read one item or the length | `scores[0]`, `scores.length` |
| Change or select items | `scores.map(x => x * 2)`, `scores.filter(x => x > 10)` |
| Combine all items | `scores.fold(0, (sum, x) => sum + x)` |
| Sort by a number or text | `entries.sortBy(e => e.name)`, or `entries.sortBy(e => -e.score)` for the highest first |
| Keep or skip the first items | `scores.take(3)`, `scores.drop(1)` |
| Run steps for each item | `for x in scores:` |

**Conditional steps.** Declare a variable with `var`, then update it in an `if` statement.

```fz
var label = "low"
if score > 90:
  label := "top"
else if score > 50:
  label := "mid"
```

**Long expressions.** Put an expression in parentheses to continue it on the next line. Indent continued lines by two spaces.

**Multiline literals.** In flows and tests, indent each level of a JSON-style struct, array or list by two spaces. Align the closing brace or bracket with the line that opened it. Keep commas between fields and elements. You can also use `items = [...]` for a struct field.

```fz
struct Data
  items: [int: 3]

flow sample() -> out: Data
  out = {
    "items": [
      10,
      20,
      30
    ]
  }
  test first item
    expect sample().items[0] == 10
```

**Tests.** The `test` command runs named tests on pure flows, including project imports. The compiler suite checks standard library examples separately.

[Browse examples](examples/) · [Standard library](modules/core/src/main/resources/stdlib/) · [Language and compiler details](CAPABILITIES.md)

## Troubleshooting

| Symptom | What to check |
| --- | --- |
| `go` or `gofmt` is missing | Check that the package still has `toolchains/go` beside `bin`. Source builds need Go on `PATH`. |
| Z3 fails to start | Check `FORMOSA_Z3_PATH` first. If the installer’s copy of `toolchains/z3/bin/z3` is missing or lacks execute permission, rerun the installer. Source builds need `z3` on `PATH` or an explicit override. |
| `no pure flow tests found` | Put a named test inside a pure `flow`, as in `first.fz`. |
| The output reflects an older edit | Run `build` on the file you want to run. Programs share the executable at `.formosa/build/go/main`. |

## Working on Formosa

For a source build, install [JDK 17 or 21](https://adoptium.net/temurin/releases/), [sbt](https://www.scala-sbt.org/download/) and [Go 1.26](https://go.dev/dl/). From the repository root, use `sbt "run test examples/calorie-goal.fz"` in place of `formosa test examples/calorie-goal.fz`. Run `sbt test` for the compiler suite or `sbt assembly` to build the CLI JAR. With Z3 installed, `sbt test` also runs the solver integration cases. Try `sbt "run verify examples/verified-clamp.fz"` to verify a program from source.

See the [native packaging guide](scripts/README.md) for local builds and GitHub Releases.
