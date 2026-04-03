# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What is Formosa

Formosa is a GenAI-based programming language. Users specify computational blocks in markdown with typed ports and I/O examples; an LLM (via OpenAI-compatible API) generates C implementations, which are validated against examples and compiled to native binaries via clang. Blocks are composed into flows — DAGs wired together by the runtime — and non-Main flows are first-class callables from other flows.

## Build & Run Commands

```bash
sbt compile                              # Typecheck and compile
sbt test                                 # Run all MUnit suites
sbt "run parse examples/add.md"          # Parse a program file, print block/flow structure
sbt "run run examples/add.md 10 20"      # Execute the MAIN flow binary with positional args
sbt "run crystallize examples/add.md"    # Compile blocks via LLM + clang, link binary
sbt assembly                             # Build fat JAR → target/scala-3.7.2/Formosa-0.1.0-SNAPSHOT-all.jar
sbt console                              # Scala 3 REPL with project classes loaded
```

Tests are in `src/test/scala/`, named `*Suite.scala`. Run a single suite with `sbt "testOnly ParserSuite"`.

## Architecture

### Core Concepts

- **Block**: A computational unit with named, typed input ports, one output port, a natural-language description, and I/O examples for validation. The LLM generates a C function implementing the block.
- **Flow**: A DAG of block and sub-flow invocations connected by **Wires**. External data enters via `IN.*` ports and leaves via a single `OUT.*` port.
- **Sub-flow**: Any flow that is not `Main` can be called from other flows using the same `result = flowName(args)` syntax as blocks. It compiles to a plain C function. Forward references and self-recursion are prevented at parse time.
- **Main flow**: The program entry point. Produces a native binary with `main()`. Cannot be called by other flows.
- **Program**: A collection of blocks + flows parsed from a single markdown file.
- **Crystallisation**: The compile-validate-store pipeline: LLM → C → clang test harness → validate examples → CAS → link binary.

### Service Wiring

`Core.scala` is the DI container. It instantiates and wires every service:
- `OpenAIApiClient` (HTTP chat completions, Java 11 HttpClient, no external HTTP lib)
- `LLMCompiler` (calls the API using `CGenerationPrompt`, strips markdown fences / `<think>` tags, retries up to 3× with harness failure output)
- `Crystalliser` (orchestrates compile → validate → store)
- `ClangCompiler` (compiles and runs a C test harness as a subprocess; captures stdout/stderr)
- `CLinker` (generates `main.c` + one `.c` per sub-flow, links all sources into a native binary)
- `CasRepository` + `BlockStorage` (SHA256-sharded CAS under `.formosa/sha256/`)

`Main.scala` dispatches the three CLI modes (parse / run / crystallize).

### Execution Pipeline

1. **Parse** (`lang/Parser.scala`, fastparse): markdown → `ProgramDef` (list of `BlockDef` + `Flow`)
2. **Compile** (`lang/compiler/LLMCompiler.scala`): `BlockDef` → C function source via LLM; prepends standard headers (`stdint.h`, `string.h` when needed)
3. **Validate** (`lang/compiler/ClangCompiler.scala`): compile C source + generated harness with clang; run binary; all examples must pass; on failure the harness stderr/stdout is fed back to the LLM for self-correction (up to 3 attempts)
4. **Store** (`versioning/cas/CasRepository.scala`): write `block.md`, `block.c`, `metadata.json`; append to `.formosa/history/{blockId}.log`; update `.formosa/lock.json` pin
5. **Link** (`lang/compiler/CLinker.scala`): topological sort of callees; generate a C function per sub-flow and `main.c` for the Main flow; invoke clang on all sources; produce a native binary at `.formosa/build/main`
6. **Run** (`Main.scala`): execute the pre-built binary as a subprocess with positional argv arguments

### Key Domain Types (`lang/FormosaProgramModel.scala`)

```
Port(name, tpe)                         // e.g. Port("a", "i32")
BlockDef(name, inputs, output, description, examples)
Wire(from: Endpoint, to: Endpoint)
Endpoint.In(port)                       // flow input
Endpoint.Out(port)                      // flow output
Endpoint.Block(owner, port)             // block or sub-flow call site
Flow(name, inputs, output, wires)       // single output port
ProgramDef(blocks, flows)
```

`Flow.getCalleeNames(flow)` returns all block and sub-flow names referenced in the flow's wires.

### Type System

| Formosa type | Alias | C type       |
|--------------|-------|--------------|
| `i32`        | `int`    | `int32_t`  |
| `i64`        | `long`   | `int64_t`  |
| `f32`        | `float`  | `float`    |
| `f64`        | `double` | `double`   |
| `string`     | `str`    | `const char*` |

Type aliases are normalised at parse time (`Parser.typeAliasMapping`). String-typed blocks automatically receive `#include <string.h>` in their source preamble. String validation uses `strcmp`; numeric validation uses `!=`.

### Prompt Architecture

`prompt/FormosaPrompt.scala` is the base trait with a shared `cType(t)` helper mapping Formosa types to C types.

`CGenerationPrompt` (object) produces:
- `renderSystem` — instructs the LLM to emit a single self-contained C function with no `#include` directives or `main`
- `renderUser(block)` — block spec with description, examples, and the required function signature
- `renderRetry(code, failures)` — multi-turn retry message with the failing code and harness output

### LLM Configuration

Default in `Core.scala`: `http://localhost:11434/v1` (local Ollama), model `qwen2.5-coder:32b`, temperature 0.2, timeout 3000 s. Override via `FormosaConfig` / `.formosa/config.yaml`.

### Versioning & Caching

- **CAS** (`.formosa/sha256/`): two-level sharding `{digest[0:2]}/{digest[2:4]}/{full_digest}/`
- **Pin file** (`.formosa/lock.json`): maps block name → current digest
- `.formosa/` is gitignored; do not commit it

## Coding Style

- Scala 3 with significant indentation; 2-space indents, no tabs
- Prefer `given`/`using`; keep functions small and pure; favor immutable collections
- `PascalCase` for classes/traits/objects, `camelCase` for methods/values
- No formatter configured — match nearby style
- Use Scaladoc (`/** ... */`) for documenting sections and non-obvious logic; never use decorative banner comments like `// ─── Section ───`
- Commit messages are short and imperative (e.g., `add string type support`)
