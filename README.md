# Formosa

Formosa is a programming language for building native programs from plain text. You describe what a function should do, give it examples, and write the code that connects the functions. Formosa uses a language model to generate Go implementations and checks them against your tests.

**Try it without an API key.** The first program uses a function that ships with Formosa.

## Quickstart

Install [JDK 17](https://adoptium.net/temurin/releases/?version=17), [sbt](https://www.scala-sbt.org/download/) and [Go 1.26](https://go.dev/dl/). Open a terminal in the repository root, where `build.sbt` lives.

### 1. Write your first program

Save this as `first.fz` next to `build.sbt`.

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
sbt "run test first.fz"
```

The first run downloads build dependencies. Look for this line near the end of the output.

```text
[test] ✓ flow 'Main' tests passed
```

### 3. Build and run

```sh
sbt "run crystallize first.fz"
sbt "run run first.fz 40 2"
```

The program prints **42**. Try different numbers in the last command.

`crystallize` builds a native executable. The first `run` in `sbt "run run ..."` starts Formosa. The second runs the last executable you built. **Build again after editing the source.**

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
sbt "run parse double.fz"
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
sbt "run crystallize double.fz"
sbt "run run double.fz 21"
```

Formosa asks the configured provider to implement `twice`, checks both examples, and builds the executable. The result is **42**. Formosa caches successful implementations locally. Changing a block’s instructions, signature, tests or referenced types can trigger fresh generation.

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
| `go` or `gofmt` is missing | Install Go and make sure its `bin` directory is on your terminal’s `PATH`. |
| The model connection fails | Check `OPENAI_BASE_URL` and `OPENAI_MODEL`. For a local provider, make sure the server is running. |
| `no pure flow tests found` | Put a named test inside a pure `flow`, as in `first.fz`. |
| The output reflects an older edit | Run `crystallize` on the file you want to run. Programs share the executable at `.formosa/build/go/main`. |

## Working on Formosa

Run `sbt test` for the compiler test suite or `sbt assembly` to build the CLI JAR. See the [repository guide](AGENTS.md) for development and packaging instructions.
