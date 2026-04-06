# Formosa

A GenAI-based programming language where you describe computation in plain markdown and an LLM generates, validates, and compiles it to a native binary.

## How it works

You write **blocks** — typed, example-driven computational units described in natural language. An LLM generates C implementations, which are validated against your examples and compiled to native binaries via clang. Blocks are wired into **flows** (DAGs), and the result is a standalone executable.

## Language syntax

### Blocks

A block is a markdown heading with a typed signature, a natural-language description, and I/O examples:

```markdown
### add(a: int, b: int) -> int
Returns the sum of the two integers.
- add(a=40, b=2) == 42
- add(a=0, b=0) == 0
```

### Flows

A flow wires blocks together into a DAG. `Main` is the program entry point:

```markdown
### Flow: Main(a: int, b: int) -> y: int
sum = add(a, b)
y   = timesTwo(sum)
```

Data enters via `IN.*` ports and exits via a single named `OUT.*` port. Non-`Main` flows are reusable sub-flows callable from other flows.

### `@import`

Split programs across multiple files using `@import`:

```markdown
@import lib/math_utils.md
@import lib/grading.md
```

Imported files contribute their blocks and sub-flows to the program.

### Type system

| Formosa type | C type        |
|--------------|---------------|
| `int`        | `int32_t`     |
| `long`       | `int64_t`     |
| `float`      | `float`       |
| `double`     | `double`      |
| `string`     | `const char*` |

### Effects / side-effectful blocks

Blocks can express side effects (e.g. printing). The runtime handles them correctly in the generated C code.

## CLI usage

```bash
sbt "run parse examples/add.md"           # Parse and print block/flow structure
sbt "run crystallize examples/add.md"     # LLM-compile, validate, and link binary
sbt "run run examples/add.md 10 20"       # Execute the pre-built binary with positional args
```

## Build commands

```bash
sbt compile          # Typecheck and compile
sbt test             # Run all test suites
sbt assembly         # Build fat JAR → target/scala-3.7.2/Formosa-0.1.0-SNAPSHOT-all.jar
sbt console          # Scala 3 REPL with project classes loaded
```

Run a single test suite:

```bash
sbt "testOnly ParserSuite"
```

## Examples

| File | What it demonstrates |
|------|----------------------|
| `examples/add.md` | Minimal single-block program |
| `examples/fib.md` | Fibonacci block |
| `examples/flow.md` | Two blocks wired in a Main flow |
| `examples/calculator.md` | Multi-operation calculator |
| `examples/geometry.md` | Geometric computations |
| `examples/electricity.md` | Physics formulas |
| `examples/logic.md` | Boolean logic |
| `examples/reverse-string.md` | String manipulation |
| `examples/print-greeting.md` | Side-effectful output |
| `examples/calorie-goal.md` | Nutrition calculation |
| `examples/grades.md` | Multi-file program using `@import`; computes weighted letter grade |

`examples/grades.md` is a good showcase of all features: multiple blocks, a Main flow, and `@import` pulling in reusable libraries from `examples/lib/`.

## Configuration

Default LLM endpoint: `http://localhost:11434/v1` (local [Ollama](https://ollama.com)), model `qwen2.5-coder:32b`. Override via `.formosa/config.yaml`.

## Artifacts

- `.formosa/sha256/` — content-addressable store of compiled blocks (block source, C source, metadata)
- `.formosa/lock.json` — pins each block name to its current digest
- `.formosa/build/main` — compiled native binary
- `.formosa/` is gitignored
