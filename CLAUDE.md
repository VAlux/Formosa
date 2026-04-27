# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Shared Context

Core Formosa purpose, capabilities, invariants, and agent hints live in [CAPABILITIES.md](CAPABILITIES.md).

There does not appear to be a native include/import mechanism for `CLAUDE.md`, so treat `CAPABILITIES.md` as a companion context file and keep it updated when language/runtime capabilities change.

## What is Formosa

Formosa is a GenAI-based programming language. Users specify computational blocks in markdown with typed ports and I/O examples; an LLM (via OpenAI-compatible API) generates C implementations, which are validated against examples and compiled to native binaries via clang. Blocks are composed into flows — expression-oriented structured programs that support conditionals, loops, mutable-looking sugar, effect tracking, and runtime-backed builtins. Non-Main flows are first-class callables from other flows.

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

## Language Syntax

### Block

```markdown
### blockName(a: type, b: type) -> [outName:] type
Description prose. May span multiple lines and paragraphs.
Bullet lists are included in the description and affect the crystallization digest.

#### Examples
- blockName(a=1, b=2) == 3
- blockName(a=0, b=0) == 0
```

### Effect block (side-effectful, no return value)

```markdown
### Effect: name(msg: string)
@effects console.write
Description prose.
```

### Builtin (runtime-provided, no LLM compilation)

```markdown
### Builtin: randomInt() -> result: int
@effects random
Description prose.
```

### Struct

```markdown
## Struct: Point
- x: double
- y: double
```

### Flow

```markdown
### Flow: Main(a: int, b: int) -> result: int
@effects console.write         # optional; declared effects must match inferred use exactly
result = add(a, b)
```

Flow body syntax:
- `name = expr` — let binding
- `var name = expr` — mutable variable declaration (sugar)
- `name := expr` — mutable reassignment (sugar)
- `_ = expr` — discard (for effects)
- `while cond:` — while loop (sugar over `loop`/`recur`)
- `if cond then thenExpr else elseExpr` — value-producing conditional
- `do:` / `yield expr` — sequenced region with explicit result
- `loop (i = 0, acc = 0):` / `recur(i+1, acc)` / `yield acc` — explicit loop-carried state
- `obj.field` — field access
- `arr[i]` — zero-based array indexing
- `{ x = 1, y = 2 }` — struct literal
- `[1, 2, 3]` — array literal (contextually typed)

Effect annotations:
- `@effects cap1, cap2` — declares an exact effect contract (inferred must match exactly)

### @import directive

```markdown
@import lib/math.md
@import types.md
```

Placed before any `##`/`###` definitions. Imports are resolved transitively, diamond-deduplicated, and cycle-detected. The `Main` flow of any imported file is excluded.

## Architecture

### Core Concepts

- **Block**: A computational unit with named, typed input ports, one output port, a natural-language description, and I/O examples for validation. The LLM generates a C function implementing the block.
- **Effect block**: A `### Effect:` block with `unit` output; compiled to a `void` C function. Effect blocks must declare `@effects`.
- **Builtin**: A `### Builtin:` declaration backed by a C runtime provider, not the LLM. Builtins must declare `@effects`; their provider family is inferred from the effect names.
- **Struct**: A named record type declared with `## Struct:`. Struct fields can use any scalar or previously-declared struct type. Fixed-size array fields are also supported.
- **Flow**: An expression-oriented structured program parsed from a `### Flow:` section. Source statements lower to an ordered ANF IR (`OrderedFlow`). A compatibility `NormalizedFlow` (wire DAG) is retained for simple flows without control structures.
- **Sub-flow**: Any non-`Main` flow callable from other flows with `result = FlowName(args)` syntax. Compiled to a plain C function. Forward references and self-recursion are rejected at parse time.
- **Main flow**: The program entry point. Produces a native binary with `main()`. Cannot be called by other flows.
- **Program**: A collection of structs + blocks + builtins + flows parsed from one or more markdown files (after `@import` resolution).
- **Crystallisation**: The compile-validate-store pipeline: LLM → C → clang test harness → validate examples → CAS → link binary.

### Service Wiring

`Core.scala` is the DI container. It instantiates and wires every service:
- `OpenAIApiClient` / `AzureOpenAIApiClient` (HTTP chat completions, Java 11 HttpClient, no external HTTP lib)
- `LLMCompiler` (calls the API using `CGenerationPrompt`, strips markdown fences / `<think>` tags, retries up to 10× with harness failure output)
- `Crystalliser` (orchestrates compile → validate → store)
- `ClangCompiler` (compiles and runs a C test harness as a subprocess; captures stdout/stderr)
- `Linker` (generates `types.h`, one `.c` per sub-flow, one `_main.c` for Main, links all sources into a native binary via clang)
- `ProviderManifest` (resolves runtime provider YAML → C source paths for builtins)
- `CasRepository` + `BlockStorage` (SHA256-sharded CAS under `.formosa/sha256/`)

`Main.scala` dispatches the three CLI modes (parse / run / crystallize).

### Execution Pipeline

1. **Parse** (`lang/Parser.scala`, fastparse): markdown + `@import` resolution → `ProgramDef` (structs + blocks + builtins + flows in both ordered and normalized IR forms)
2. **Compile** (`lang/compiler/LLMCompiler.scala`): `BlockDef` → C function source via LLM; prepends standard headers (`stdint.h`, `string.h` when needed) and struct/array typedefs
3. **Validate** (`lang/compiler/ClangCompiler.scala`): compile C source + generated harness with clang; run binary; all examples must pass; on failure the harness output is fed back to the LLM for self-correction (up to 10 attempts)
4. **Store** (`versioning/cas/CasRepository.scala`): write `block.md`, `block.c`, `metadata.json`; append to `.formosa/history/{blockId}.log`; update `.formosa/lock.json` pin
5. **Link** (`lang/compiler/Linker.scala`): emit `types.h` with all struct/array typedefs; generate C via `StructuredFlowCGenerator` for each sub-flow and for Main; resolve provider C sources for builtins; invoke clang on all sources; produce native binary at `.formosa/build/main`
6. **Run** (`Main.scala`): execute the pre-built binary as a subprocess with positional argv arguments

### Key Domain Types (`lang/FormosaProgramModel.scala`)

```
FormosaType:
  Int32 | Int64 | Float32 | Float64 | String | Bool | Unit
  Named(name)                          // struct reference
  Array(elementType, size)             // fixed-size array, e.g. [int: 16]

Port(name, tpe: FormosaType)
FieldDef(name, tpe: FormosaType)
StructDef(name, fields: List[FieldDef])
Example(args: ujson.Arr, value: ujson.Value)
BlockDef(name, inputs, output, description, examples,
         isEffect, declaredEffects, inferredEffects)
BuiltinDef(name, inputs, output, description,
           provider, declaredEffects)
Block(definition: BlockDef, cSource: String)

// Source-level flow AST
FlowExpr: Var | Literal | Call(callId, callee, args) | Field | StructLiteral
        | ArrayLiteral | Index | IfThenElse | Do | Loop | Yield | Recur
FlowStmt: Let(FlowBinding) | Discard(FlowExpr)
FlowRegion(statements, result)
LoopBinding(name, initialValue)
LoopBody(statements, result)
Flow(name, inputs, output, statements, declaredEffects, inferredEffects)

// Ordered ANF IR (production codegen path)
OrderedAtom: Var | Literal | Struct | Field | Array | Index
OrderedValue: Atom | Call(callId, callee, args) | Yield | Recur | Condition | Loop
OrderedStmt: Let(OrderedBinding) | Discard(OrderedValue)
OrderedRegion(statements, result)
OrderedFlow(name, inputs, output, statements)

// Compatibility wire IR (simple flows only, retained for tests/debug)
Endpoint: In(port) | Out(port) | Const(literal) | Block(owner, port, callId)
        | Struct | Array | Field | Index
Wire(from: Endpoint, to: Endpoint)
NormalizedFlow(name, inputs, output, wires)

ProgramDef(structs, blocks, builtins, flows,
           orderedFlows, normalizedFlows)
```

`CallId(value: String)` uniquely identifies a call site within a flow so repeated calls to the same callee remain distinct throughout the pipeline.

`EffectSet = Set[String]` — capability names such as `"console.write"`, `"time.sleep"`, `"random"`.

### Type System

| Formosa type   | C type         |
|----------------|----------------|
| `int`          | `int32_t`      |
| `long`         | `int64_t`      |
| `float`        | `float`        |
| `double`       | `double`       |
| `string`       | `const char*`  |
| `bool`         | `int` (0/1)    |
| `unit`         | `void`         |
| `[type: N]`    | typedef struct wrapping `type arr[N]` |
| `StructName`   | typedef struct with matching fields    |

String-typed blocks automatically receive `#include <string.h>` in their source preamble. String validation uses `strcmp`; numeric/bool validation uses `!=`.

### Prompt Architecture

`prompt/FormosaPrompt.scala` is the base trait with a shared `cType(t: FormosaType)` helper mapping Formosa types to C types.

`CGenerationPrompt` (object) produces:
- `renderSystem` — instructs the LLM to emit a single self-contained C function with no `#include` directives or `main`
- `renderSystemForEffect` — variant for effect blocks that permits I/O (`printf`, etc.)
- `renderUser(block, structs)` — block spec with description, examples, struct typedefs, and the required function signature
- `renderRetry(code, failures, structs, types)` — multi-turn retry message with the failing code and harness output

### Structured Flow Code Generation

`lang/compiler/StructuredFlowCGenerator.scala` emits C from `OrderedFlow`:
- Preserves exact source evaluation order through the ordered IR
- Generates `while(1)` with `break`/`continue` for `yield`/`recur` in loop bodies
- Emits locally-inferred array typedef headers when temporaries introduce new array types
- Handles `if`/`else` branching and nested `do` regions

### Runtime Providers

Providers supply C implementations for builtins. Manifests live at `src/main/resources/stdlib/platform/providers/<family>/<impl>/provider.yaml` and list the C source files and the builtin-name → C-symbol bindings.

Built-in provider families:
- `time` / `posix` — `sleepMs`, `nowMs`
- `random` / `libc` — `randomInt`
- `terminal` / `posix` — `terminalEnableRaw`, `terminalRestore`, `readKey`
- `fs` / `posix` — text and binary filesystem operations
- `env` / `posix` — environment variable access
- `process` / `posix` — shell-backed process execution
- `log` / `posix` — stderr diagnostic logging

Provider implementations are selected automatically from bundled host-OS defaults.

### LLM Configuration

Configured via `.formosa/config.yaml` (auto-created with defaults on first run):

```yaml
open-ai-client:
  base-url: "http://localhost:11434/v1"   # local Ollama by default
  model: "qwen2.5-coder:32b"
  timeout-seconds: 3000

# Optional Azure OpenAI alternative (takes precedence if present):
# azure-open-ai-client:
#   endpoint: "..."
#   deployment-name: "..."
#   api-key: "..."

debug:
  build-artifacts: false    # when true, writes .c and _harness.c to .formosa/build/
```

String values accept `${VAR}` and `${VAR:-default}` environment variable placeholders.

### Versioning & Caching

- **CAS** (`.formosa/sha256/`): two-level sharding `{digest[0:2]}/{digest[2:4]}/{full_digest}/`
- **Pin file** (`.formosa/lock.json`): maps block name → `{ ref, defHash }`; a matching `defHash` skips re-crystallization entirely
- `.formosa/` is gitignored; do not commit it

## Coding Style

- Scala 3 with significant indentation; 2-space indents, no tabs
- Prefer `given`/`using`; keep functions small and pure; favor immutable collections
- `PascalCase` for classes/traits/objects, `camelCase` for methods/values
- No formatter configured — match nearby style
- Use Scaladoc (`/** ... */`) for documenting sections and non-obvious logic; never use decorative banner comments like `// ─── Section ───`
- Commit messages are short and imperative (e.g., `add string type support`)
