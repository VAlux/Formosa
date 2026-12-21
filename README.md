# Formosa

Formosa is a programming language for building native programs from plain text. You describe what a function should do, give it examples, and write the code that connects the functions. Formosa uses a language model to generate Go implementations and checks them against your tests.

**Try it without an API key.** The first program uses a function that ships with Formosa.

## Install on Apple Silicon

The macOS arm64 package includes the native compiler and its own Go toolchain. You don’t need Java, sbt, Go or an API key for the quickstart.

```sh
curl -fsSL https://github.com/VAlux/Formosa/releases/latest/download/install.sh | sh
```

The [installer](scripts/install.sh) checks the archive’s SHA-256, installs under `~/.local/share/formosa` and links `~/.local/bin/formosa`. Run the same command to upgrade. If your shell can’t find `formosa`, run this line and add it to `~/.zshrc` for future terminals.

```sh
export PATH="$HOME/.local/bin:$PATH"
```

For a manual install, extract the [release archive](https://github.com/VAlux/Formosa/releases/latest) and add its `formosa/bin` directory to your `PATH`. Keep `toolchains` alongside `bin`. For other platforms, see [building from source](#working-on-formosa).

## Quickstart

### 1. Write your first program

Save this as [`first.fz`](examples/first.fz) in a new directory and open a terminal there.

```fz
@import std/foundation/int.fz

flow Main(a: int, b: int) -> total: int
  total = add(a, b)

  test adds two numbers
    expect Main(40, 2) == 42
```

- `@import` brings in integer functions, including `add`.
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
formosa crystallize first.fz
formosa run first.fz 40 2
```

The program prints **42**. Try different numbers in the last command.

`crystallize` builds a native executable. `run` starts the last executable you built. **Build again after editing the source.**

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

### Connect a model

Formosa creates `.formosa/config.yaml` on first use. It defaults to a local OpenAI-compatible server at `http://localhost:11434/v1`. Set `OPENAI_MODEL` to a model your server provides.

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

Use `formosa verify` to check whether a pure flow meets its guarantees for every input that satisfies its preconditions. Verification is optional. It needs the Z3 executable on `PATH` or an executable path in `FORMOSA_Z3_PATH`. On macOS you can install it with `brew install z3`. Verification works without Go, model configuration, API keys or generated artifacts.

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

**Read the assumptions in the report.** A proof of `Main` depends on the listed blocks meeting their contracts. Formosa checks the flow logic and basic contract consistency. Generated block implementations remain unchecked by the verifier. Keep writing executable tests for them. Contracts leave generation and cached artifacts unchanged.

Contracts support `int`, `long`, `bool`, parentheses, `+`, `-`, `*`, comparisons, `and`, `or`, `not` and `implies`. Integers wrap at 32 or 64 bits. [verification-overflow.fz](examples/verification-overflow.fz) demonstrates why adding one can make a number smaller. [verification-precondition.fz](examples/verification-precondition.fz) passes a potentially negative upper bound to `clamp`. Both examples intentionally fail.

```sh
formosa verify examples/verification-overflow.fz
formosa verify examples/verification-precondition.fz
```

The first reports `x = 2147483647` and `result = -2147483648`. Add `@requires x < 2147483647` to its flow to exclude overflow. In the second, add `@requires limit >= 0` to the flow to establish the block precondition.

## Language at a glance

Use UTF-8 `.fz` files. Start declarations in the first column and indent each level with **two spaces**. Put imports before declarations and tests after the body.

| To do this | Use | Example |
| --- | --- | --- |
| Describe a pure function | `block` with a signature, instructions and tests | [Reverse a string](examples/reverse-string.fz) |
| Connect functions | `flow` with calls and local bindings | [Add and double](examples/flow.fz) |
| Group related fields | `struct` with typed fields | [Vectors](examples/geometry.fz) |
| Repeat work | `var`, `while` and `:=` | [Sum a sequence](examples/mutable-sum.fz) |
| Read input or print text | Import terminal functions | [Interactive greeting](examples/terminal-prompt.fz) |
| Describe a side effect | `effect` with an `@effects` declaration | [Print a greeting](examples/print-greeting.fz) |
| Split a program into files | `@import` with a relative path | [Grade calculator](examples/grades.fz) |
| Serve HTML, CSS and JavaScript | `asset` for generated content or `static asset` for literal text | [Flight control UI](examples/flight-control-system/ui.fz) |

**Comments.** Use standalone `//` lines in code. Inside a block description or literal asset, those lines become part of the content.

**Types.** Use `int`, `long`, `float`, `double`, `bool` and `string` for scalar values. Use `bytes` for binary data, `[int: 4]` for an array of four integers and `unit` for no return value. Pass scalar arguments to `Main` in declaration order.

**Tests.** The `test` command runs tests on pure flows. Their dependencies need bundled or previously built implementations. Formosa checks a block’s own tests when it generates that block.

[Browse examples](examples/) · [Standard library](modules/core/src/main/resources/stdlib/) · [Language and compiler details](CAPABILITIES.md)

## Troubleshooting

| Symptom | What to check |
| --- | --- |
| `go` or `gofmt` is missing | Check that the package still has `toolchains/go` beside `bin`. Source builds need Go on `PATH`. |
| The model connection fails | Check `OPENAI_BASE_URL` and `OPENAI_MODEL`. For a local provider, make sure the server is running. |
| `no pure flow tests found` | Put a named test inside a pure `flow`, as in `first.fz`. |
| The output reflects an older edit | Run `crystallize` on the file you want to run. Programs share the executable at `.formosa/build/go/main`. |

## Working on Formosa

For a source build, install [JDK 17 or 21](https://adoptium.net/temurin/releases/), [sbt](https://www.scala-sbt.org/download/) and [Go 1.26](https://go.dev/dl/). From the repository root, use `sbt "run test examples/first.fz"` in place of `formosa test examples/first.fz`. Run `sbt test` for the compiler suite or `sbt assembly` to build the CLI JAR. With Z3 installed, `sbt test` also runs the solver integration cases. Try `sbt "run verify examples/verified-clamp.fz"` to verify a program from source.

See the [native packaging guide](scripts/README.md) for local builds and GitHub Releases.
