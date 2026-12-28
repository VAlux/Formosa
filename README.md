<h1 align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="design/logos/formosa-magpie-glide-dark.png">
    <img src="design/logos/formosa-magpie-glide.png" alt="Formosa" width="480">
  </picture>
</h1>

Formosa is a programming language for building native programs from plain text. You describe what a function should do, give it examples, and write the code that connects the functions. Formosa uses a language model to generate Go implementations and checks them against your tests.

**Try it without an API key.** The first program uses a function that ships with Formosa.

For `.fz` syntax highlighting, see [Zed and Neovim setup](editors/README.md).

## Install on Apple Silicon

The macOS arm64 package requires macOS 13.3 or later. It includes the native compiler, a private Go SDK and Z3. You can run the quickstart and verify flows without installing additional tools or setting up a model.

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
Include zero and negative tests and run the checks without a model.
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

`build` links a native executable without calling a model. `run` starts the last executable you built. **Build again after editing the source.**

## Write a function in plain English

A **flow** contains steps you write. A **block** describes a function for the model to implement. Save this second program as `double.fz`.

```fz
block twice(n: int) -> int
  Return the input multiplied by two.

  test positive number
    expect twice(21) == 42

  test negative number
    expect twice(-3) == -6

flow Main(n: int) -> result: int
  result = twice(n)
```

Check the syntax and types without calling a model.

```sh
formosa parse double.fz
```

### Write the code yourself

You or a coding agent can implement the block without a model. List what is needed first.

```sh
formosa implement double.fz
```

The list shows the Go signature, `func twice(n int32) int32`. Save this as `twice.go`.

```go
func twice(n int32) int32 {
	return n * 2
}
```

Formosa compiles the file, runs both examples and stores the result. Then build as before.

```sh
formosa implement double.fz twice=twice.go
formosa build double.fz
formosa run double.fz 21
```

A Go file holds one function. Put helpers inside it. For an `asset` block, supply the HTML, CSS or JavaScript file. Add
`--json` for output that an agent can read. **Checking a block runs its code, so only submit code you trust.**

Changing the block's description, signature, tests or types makes its code stale. Submit a new file or use `crystallize`
to have a model write one. Undoing the change brings the earlier code back.

To share stored code through Git, commit the block store and ignore the rest of `.formosa/`.

```gitignore
.formosa/*
!.formosa/backends/
.formosa/backends/*/history/
```

### Connect a model

`formosa crystallize` creates `.formosa/config.yaml` on first use. Other commands use the same defaults without writing the file. It defaults to a local OpenAI-compatible server at `http://localhost:11434/v1`. Set `OPENAI_MODEL` to a model your server provides.

For a hosted OpenAI-compatible provider, set these variables in your terminal. Replace the example values with your provider’s details.

```sh
export OPENAI_BASE_URL="https://your-provider.example/v1"
export OPENAI_MODEL="your-model-name"
export OPENAI_API_KEY="your-api-key"
```

Now build and run the second program.

```sh
formosa crystallize double.fz
formosa run double.fz 21
```

Formosa asks the configured provider to implement `twice`, checks both examples, and builds the executable. The result is **42**. Formosa caches successful implementations locally. Changing a block’s instructions, signature, tests or referenced types can trigger fresh generation.

## Verify a flow

Use `formosa verify` to check whether a pure flow meets its guarantees for every input that satisfies its preconditions. The Apple Silicon package includes Z3, so you can verify local files offline without Go, model configuration, API keys or generated artifacts.

Source builds use `z3` on `PATH`. On macOS you can install it with `brew install z3`. Set `FORMOSA_Z3_PATH` to an executable path to override the solver in either build.

In [verified-clamp.fz](examples/verified-clamp.fz), the block promises to return a value within the supplied bounds. The flow must establish that the lower bound is at most the upper bound before it can use that promise.

```fz
block clamp(x: int, low: int, high: int) -> int
  @requires low <= high
  @ensures result >= low
  @ensures result <= high

  Restrict x to the inclusive range between low and high.

flow Main(score: int) -> grade: int
  @ensures result >= 0
  @ensures result <= 100

  grade = clamp(score, 0, 100)
```

Place each clause on its own line before the body. All `@requires` clauses must hold together. They can use the inputs. All `@ensures` clauses must then hold together. They can also use `result`, which names the return value even when the output is named `grade`. Reserve `result` for that purpose.

```sh
formosa verify examples/verified-clamp.fz
formosa verify examples/verified-composition.fz --flow Main --timeout 30
```

By default the command checks all flows with `@ensures` in the resolved program, including imports. Use `--flow` to select one such flow and its dependencies. The timeout defaults to 10 seconds per solver query. The command exits with code 1 if it finds a counterexample, cannot finish a proof, encounters unsupported code or has no valid target.

**Read the assumptions in the report.** A proof of `Main` depends on the listed blocks meeting their contracts. Formosa checks the flow logic and basic contract consistency. By default, generation leaves block contracts as assumptions. If the local cache contains matching verified implementations, Formosa rechecks them and lists each successful proof separately.

Contracts support `int`, `long`, `bool`, parentheses, `+`, `-`, `*`, comparisons, `and`, `or`, `not` and `implies`. Integers wrap at 32 or 64 bits. [verification-overflow.fz](examples/verification-overflow.fz) demonstrates why adding one can make a number smaller. [verification-precondition.fz](examples/verification-precondition.fz) passes a potentially negative upper bound to `clamp`. Both examples intentionally fail.

```sh
formosa verify examples/verification-overflow.fz
formosa verify examples/verification-precondition.fz
```

The first reports `x = 2147483647` and `result = -2147483648`. Add `@requires x < 2147483647` to its flow to exclude overflow. In the second, add `@requires limit >= 0` to the flow to establish the block precondition.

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
enums. Pick a pure flow other than `Main` with postconditions and no preconditions. Standard
library blocks such as `lte` ship with Formosa. Other reachable function blocks need matching
local pins. Neither export nor inspection calls a model.

Standard library blocks have no postconditions, so a flow that calls one exports and runs its
examples but cannot be `PROVEN`. Use a contracted block when CI must require the proof.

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
and rerun the report. Proofs of pinned blocks count only with the same Z3 build and timeout that
recorded them, so use the same Formosa release in CI. See the [swap and restore walkthrough](examples/flight-control-system/verification.md#export-swap-and-restore).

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
- **Artifacts** distinguishes a changed definition from a missing local implementation. It predicts the
  ordinary build and, for contracted blocks, the verified build. Relinking reflects changes to reachable
  runtime inputs. An empty local cache can require generation even with unchanged sources.
- **Proofs** identifies affected obligations conservatively. Add `--recheck` for actual results on all
  reachable guarantees. A library without `Main` checks its contracted flows and has no executable
  prediction. Use `--timeout 30` or `--proofs FILE` with `--recheck` as for `report`.

The cache uses one definition digest and proof format. Older application pins will miss on the next
build. Snapshot and impact commands leave them on disk.

The default baseline is per entry under `.formosa/snapshots/`. Running `snapshot` again replaces it
atomically after successful analysis. For CI, use `formosa snapshot main.fz --output baseline.json`
and `formosa impact main.fz --baseline baseline.json --json` with matching project-relative paths.
Keep the snapshot as a comparison artifact. It contains names, relative locations, fingerprints and
dependency metadata. It cannot restore source or supply proof evidence.

Neither command contacts a model or runs Go. The default preview needs no solver. It reads local
cache records without changing them. The JSON output has `changes`, `review`, `tests`,
`proofs`, `artifacts`, `relink`, `verification`, `diagnostics` and `summary`. Follow each finding's
`path` from cause to consumer. A null `verification` means no recheck ran. Check `complete` before
using predictions. Invalid input, missing or incompatible baselines and failed or inconclusive checks
exit with status 1. An edit that needs review can still exit successfully.

## Inspect guarantees and enforce them in CI

Run `formosa report` to see which guarantees hold for the program reachable from `Main`.
The inventory includes compiler-generated callables and references inside static assets.
It excludes unused declarations and calls made only by tests. For a library without `Main`, use
[`formosa verify`](#verify-a-flow).

```sh
formosa report examples/verified-clamp.fz
formosa report examples/verified-clamp.fz --json
formosa report examples/verified-clamp.fz --require-proven Main
formosa report examples/verified-clamp.fz --require-proven Main --require-proven clamp --json
```

With an empty cache, `Main` is **CONDITIONAL** on `clamp`. The block is **ASSUMED** and its two declared
tests have unconfirmed execution. With matching [verified block evidence](#verify-generated-blocks),
Formosa replays the proof. A successful replay makes both callables **PROVEN**. The report then shows
that the generation harness passed both tests.

| Status | What it establishes |
|---|---|
| `PROVEN` | The obligations hold under the stated preconditions, with every block assumption discharged. |
| `CONDITIONAL` | The flow proof depends on the listed block contracts. |
| `ASSUMED` | A proof relies on this block's contract without a successful implementation replay. |
| `TESTED` | Matching evidence confirms tests only. |
| `TRUSTED` | The runtime or compiler supplies this implementation. |
| `UNCHECKED` | No applicable proof or confirmed tests establish a guarantee. |
| `FAILED` | A counterexample or inconsistent contract refutes an obligation. |
| `INCONCLUSIVE` | Unsupported behavior, a failed dependency, a timeout or a checker error prevented verification. |

Reporting works offline and leaves the cache untouched. It runs no model, Go tool, executable or test
harness. Use `--timeout seconds` for the per-query deadline (default 10) and `--proofs FILE` for
[explicit proofs](#supply-an-explicit-proof-with-antt-experimental). Only a matching verified record
confirms generation tests. Ordinary cached code and flow test declarations leave execution unconfirmed.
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
| `callables` | `Main` first, then names in sorted order. Each entry includes its signature, source, effects, dependencies, origin, status, assumptions, properties, proof and tests. Code stored with `formosa implement` has origin `supplied`. |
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

For blocks, `proof.state` is `matching`, `missing`, `stale` or `corrupt`. A change to the definition,
resolved contracts, solver or timeout can make evidence stale. Inspect `proof.explanation` and
`proof.replay` separately. `tests` gives the declared names, count, harness evidence state and
`confirmed` flag. Unavailable optional fields use `null`.

With `report --export DIR --json`, the `export` object has `backend`,
`root`, `name`, `digest` and nullable `replaced`. The selected root appears first. Confirmed
examples refer to the export run. A replacement has origin `replacement`. The digest identifies
the released source files, target and exporter versions. If the bundle cannot be validated, the
command exits 1 with diagnostics and `export` is `null`.

## Verify generated blocks

Use `--verified` to ask the configured model for restricted implementations of reachable contracted blocks. This build needs your usual provider settings. The native package supplies Go and Z3. Run `verify` separately to check how flows use those blocks.

```sh
formosa crystallize examples/verified-clamp.fz --verified
formosa verify examples/verified-clamp.fz
```

For example, the model can implement `clamp` with two lines of intermediate representation (IR).

```text
let bounded: int = if x < low then low else x
return if bounded > high then high else bounded
```

Formosa checks the types, asks Z3 to prove every postcondition under the preconditions, then translates the proven IR to Go and runs the block tests. Counterexamples include inputs and the candidate's result. The model can use them to correct its next attempt. **Keep writing tests.** A block that always returns the lower bound meets a range guarantee alone but fails the upper-bound example in [verified-clamp.fz](examples/verified-clamp.fz).

Each contracted block needs at least one `@ensures` and a pure signature using only `int`, `long` and `bool`. An inconclusive proof or exhausted retries stop that block from being built. Use `--verified --timeout 30` to allow 30 seconds per solver query and use the same `--timeout 30` when verifying the flow. Blocks without contracts, assets and effects keep their usual generation paths. Omitting `--verified` preserves ordinary generation and cache behavior.

With matching evidence, the second command reports `Reverified block IR: clamp.` and zero block assumptions. A missing or stale record leaves the assumption visible. Edits to the block’s own contract, a different Z3 executable or a different solver timeout can invalidate evidence. **The proof covers the IR.** Go lowering, compilation and the runtime remain trusted. The report makes no claim about a previously built binary.

To write the IR yourself, put it in a file and run `formosa implement program.fz clamp=clamp.ir --verified`.

## Language at a glance

Use UTF-8 `.fz` files. Start declarations in the first column and indent each level with **two spaces**. Put imports before declarations and tests after the body.

| To do this | Use | Example |
| --- | --- | --- |
| Describe a pure function | `block` with a signature, instructions and tests | [Calculator](examples/calculator.fz) |
| Compute and connect functions | `flow` with operators, calls and local bindings | [Calorie goal](examples/calorie-goal.fz) |
| Build text from values | `f"{won} won of {played}"` or `+` | [Console pong results](examples/console-pong/record.fz) |
| Name a fixed value | `const Limit = 28000` | [Console pong rules](examples/console-pong/rules.fz) |
| Group related fields | `struct` with typed fields | [Focus timer state](examples/focus-timer/timer.fz) |
| Repeat work | `var`, `while` and `:=` | [Focus timer loop](examples/focus-timer/main.fz) |
| Count through numbers | `for x in 0..10:` | [Console pong court](examples/console-pong/view.fz) |
| Keep any number of values | `list<int>` with `map`, `filter`, `fold` and `for x in xs:` | [Leaderboard](examples/leaderboard.fz) |
| Read input or print text | Import terminal functions | [Focus timer](examples/focus-timer/main.fz) |
| Describe a side effect | `effect` with an `@effects` declaration | [Console snake](examples/console-snake.fz) |
| Split a program into files | `@import` with a relative path | [Grade calculator](examples/grades.fz) |
| Serve HTML, CSS and JavaScript | `asset` for generated content or `static asset` for literal text | [Flight control UI](examples/flight-control-system/ui.fz) |

**Comments.** Use standalone `//` lines in code. Inside a block description or literal asset, those lines become part of the content.

**Types.** Use `int`, `long`, `float`, `double`, `bool` and `string` for scalar values. Use `bytes` for binary data, `[int: 4]` for an array of four integers, `list<int>` for a list of any length and `unit` for no return value. Pass scalar arguments to `Main` in declaration order.

Formosa works out the type of a local value. Write it yourself where the value alone doesn't show it, such as an empty list or a struct whose fields fit several structs.

```fz
names: list<string> = []
var total: long = 0
corner: Point = {x: 0, y: 0}
```

`parse` checks every flow and test, including those that `Main` doesn't use. Number types never convert on their own, so use `intToLong` or `longToInt`. Flows and structs can use ones declared later in the file.

**Constants.** Write `const Limit = 28000` at the top level to name a number, string, `true` or `false`. Use the name in flows, contracts and tests, also from files that import it. A number takes the type it needs, just like a literal.

**Text.** Join strings with `+`, or write `f"{won} won of {played}"` to put values into text. Braces accept any expression that gives a number, `bool` or `string`. Write `{{` and `}}` for literal braces. Strings without the `f` stay as written.

**Struct updates.** Write `{timer with paused: true}` to copy a struct and replace the named fields. The original value stays the same.

**Ranges.** Write `for x in 0..10:` to run the lines below it for 0 to 9. The upper bound is excluded, and both bounds are `int` or `long`. Update variables declared with `var` inside the loop. Write `for _ in 0..3:` when you don't need the number.

**Lists.** Write `list<int>[1, 2]` for a list, or just `[1, 2]` where a list is expected. An empty list needs its type unless the context gives it. Lists never change. Each operation returns a new one.

| To do this | Write |
| --- | --- |
| Add an item or join lists | `scores + [n]`, `first + second` |
| Read one item or the length | `scores[0]`, `scores.length` |
| Change or select items | `scores.map(x => x * 2)`, `scores.filter(x => x > 10)` |
| Combine all items | `scores.fold(0, (sum, x) => sum + x)` |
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

**Tests.** The `test` command runs tests on pure flows. Their dependencies need bundled or previously built implementations. Formosa checks a block’s own tests when it generates that block.

[Browse examples](examples/) · [Standard library](modules/core/src/main/resources/stdlib/) · [Language and compiler details](CAPABILITIES.md)

## Troubleshooting

| Symptom | What to check |
| --- | --- |
| `go` or `gofmt` is missing | Check that the package still has `toolchains/go` beside `bin`. Source builds need Go on `PATH`. |
| Z3 fails to start | Check `FORMOSA_Z3_PATH` first. If the installer’s copy of `toolchains/z3/bin/z3` is missing or lacks execute permission, rerun the installer. Source builds need `z3` on `PATH` or an explicit override. |
| The model connection fails | Check `OPENAI_BASE_URL` and `OPENAI_MODEL`. For a local provider, make sure the server is running. |
| `no pure flow tests found` | Put a named test inside a pure `flow`, as in `first.fz`. |
| The output reflects an older edit | Run `build` or `crystallize` on the file you want to run. Programs share the executable at `.formosa/build/go/main`. |

## Working on Formosa

For a source build, install [JDK 17 or 21](https://adoptium.net/temurin/releases/), [sbt](https://www.scala-sbt.org/download/) and [Go 1.26](https://go.dev/dl/). From the repository root, use `sbt "run test examples/calorie-goal.fz"` in place of `formosa test examples/calorie-goal.fz`. Run `sbt test` for the compiler suite or `sbt assembly` to build the CLI JAR. With Z3 installed, `sbt test` also runs the solver integration cases. Try `sbt "run verify examples/verified-clamp.fz"` to verify a program from source.

See the [native packaging guide](scripts/README.md) for local builds and GitHub Releases.
