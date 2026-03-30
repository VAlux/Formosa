# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What is Formosa

Formosa is a GenAI-based programming language. Users specify computational blocks in markdown with typed ports and examples; an LLM (via OpenAI-compatible API) generates WebAssembly (WAT/WASM) implementations, which are validated against examples and executed in a DAG-based runtime.

## Build & Run Commands

```bash
sbt compile                              # Typecheck and compile
sbt test                                 # Run all MUnit suites
sbt "run parse examples/add.md"          # Parse a program file, print block/flow structure
sbt "run run examples/add.md"            # Execute the MAIN flow (hardcoded inputs: a=10, b=20)
sbt "run crystallize examples/add.md"    # Compile blocks via LLM + assembler, persist to CAS
sbt assembly                             # Build fat JAR → target/scala-3.7.2/Formosa-0.1.0-SNAPSHOT-all.jar
sbt console                              # Scala 3 REPL with project classes loaded
```

Tests are in `src/test/scala/`, named `*Suite.scala`. Run a single suite with `sbt "testOnly ASTToolkitSuite"`.

## Architecture

### Core Concepts

- **Block**: A computational unit with named, typed input ports, one output port, a natural-language description, and I/O examples for validation.
- **Flow**: A DAG of block invocations connected by **Wires**. External data enters via `IN.*` ports and leaves via `OUT.*` ports.
- **Program**: A collection of blocks + flows parsed from a single markdown file.
- **Crystallisation**: The compile-validate-store pipeline: LLM → WAT → WASM → run examples → CAS.

### Service Wiring

`Core.scala` is the DI container. It instantiates and wires every service:
- `OpenAIApiClient` (HTTP chat completions, Java 11 HttpClient, no external HTTP lib)
- `LLMCompiler` (calls the API using `WatGenerationPrompt` or `JsonASTGenerationPrompt`, strips markdown fences / `<think>` tags)
- `Crystalliser` (orchestrates compile → assemble → validate)
- `Wat2WasmBundledAssembler` (embeds the `wabt` binary for WAT→WASM)
- `GraalWasmRunner` (GraalVM Polyglot WASM execution)
- `DagExecutor` (topological flow execution with type validation)
- `CasRepository` + `BlockStorage` (SHA256-sharded CAS under `.formosa/sha256/`)
- `BlockExecutionCache` (memoisation under `.formosa/excache/`)

`Main.scala` dispatches the three CLI modes (parse / run / crystallize).

### Execution Pipeline

1. **Parse** (`lang/Parser.scala`, fastparse): markdown → `ProgramDef` (list of `BlockDef` + `Flow`)
2. **Compile** (`lang/compiler/LLMCompiler.scala`): `BlockDef` → WAT text via LLM API call
3. **Assemble** (`lang/assembler/Wat2WasmBundledAssembler.scala`): WAT text → WASM bytecode (bundled wabt)
4. **Validate**: execute each `BlockDef` example via `GraalWasmRunner`; all must pass
5. **Store** (`versioning/cas/CasRepository.scala`): write `block.md`, `block.wat`, `block.wasm`, `metadata.json`; append to `.formosa/history/{blockId}.log`; update `.formosa/lock.json` pin
6. **Run** (`lang/runtime/DagExecutor.scala`): topological traversal; load pinned WASM from CAS; execute blocks; memoize results in execution cache

### Key Domain Types (`lang/FormosaProgramModel.scala`)

```
Port(name, type)           // e.g. Port("a", "i32")
BlockDef(name, inputs, output, description, examples)
Wire(from: PortRef, to: PortRef)
Flow(name, wires)
ProgramDef(blocks, flows)
```

### Prompt Architecture

`prompt/FormosaPrompt.scala` is the base trait (includes `watScalar` type helper).
`WatGenerationPrompt` and `JsonASTGenerationPrompt` each produce a system message + user message pair. The JSON AST path uses a structured schema (`src/main/resources/grammar/AST.json`) and `ASTToolkit.scala` converts the JSON AST into WAT syntax.

### LLM Configuration

Default in `Main.scala`: `http://localhost:11434/v1` (local Ollama), model `codellama:34b`, temperature 0.2, timeout 3000s. Override via `OpenAIClientConfig` for production/other providers.

### Versioning & Caching

- **CAS** (`.formosa/sha256/`): two-level sharding `{digest[0:2]}/{digest[2:4]}/{full_digest}/`
- **Pin file** (`.formosa/lock.json`): maps block name → current digest
- **Execution cache** (`.formosa/excache/`): key = SHA256(block_digest + args bytes)
- `.formosa/` is gitignored; do not commit it

## Coding Style

- Scala 3 with significant indentation; 2-space indents, no tabs
- Prefer `given`/`using`; keep functions small and pure; favor immutable collections
- `PascalCase` for classes/traits/objects, `camelCase` for methods/values
- No formatter configured — match nearby style
- Use Scaladoc (`/** ... */`) for documenting sections and non-obvious logic; never use decorative banner comments like `// ─── Section ───`
- Commit messages are short and imperative (e.g., `add execution cache to the DAG execution process`)
