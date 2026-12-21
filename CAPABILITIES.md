# Formosa Capabilities

## Project Description
Formosa is a plain-text programming language and toolchain for building typed native programs with a mix of natural-language block specifications, declarative tests, explicit flow wiring, and runtime-backed builtins. A Formosa program is written in UTF-8 plain text (`.fz`), parsed into a backend-neutral typed program model, lowered by the selected backend, compiled, and linked into an executable under `.formosa/build/<backend>/main`.

At a high level, Formosa lets users:

- describe pure functions as natural-language blocks with typed signatures and executable tests
- describe side effects explicitly through effect blocks and builtins
- describe browser assets (HTML/CSS/JavaScript) as natural-language `Asset` blocks that crystallize through the LLM
  and are placed on disk alongside the binary
- compose programs in user-authored typed flows rather than raw generated code
- verify pure flow contracts independently of model providers, the Go backend and cached artifacts
- import source modules from local files or bundled stdlib modules
- crystallize only the reachable uncached blocks through an LLM
- validate generated behavior against tests before linking
- reuse cached or bundled block artifacts instead of regenerating everything

This repository contains the language parser, semantic model, flow normalization, backend contracts, the Go backend, LLM-driven crystallization pipeline, backend linking/tooling, test harness generation, standard-library-backed runtime generation, and the CLI used to parse, test, crystallize, and run Formosa programs.

## Core Mental Model For Agents
Formosa is not a general chat app or prompt runner. It is a compiler-oriented system with a source language, typed IR, backend code generation, backend runtime emission, and a reproducible build pipeline. When changing behavior, keep the full pipeline in mind:

1. Resolve imports and parse `.fz` source into structs, blocks, builtins, flows, and tests.
2. Validate prompt interpolation, signatures, effects, types, and callable structure.
3. Normalize expression-oriented flows into an ordered representation suitable for backend generation.
4. Crystallize only the reachable fluid blocks from `Main`, using cached artifacts or bundled stdlib artifacts when possible.
5. Validate generated blocks with harness tests.
6. Link reachable flows, crystallized blocks, and runtime-backed builtins into the native binary.

Reachability from `Main` matters: crystallization, linking, and some reporting only consider the transitive callable set used by the program entrypoint.

## Source syntax

Use `.fz` for programs and imports. Declarations start in column one with `struct`, `block`, `effect`,
`builtin`, `flow`, `asset` or `static asset`. Indent bodies by two spaces per level. Metadata precedes
the body. Named `test <name>` cases follow the body at the same indentation with assertions one level
deeper. Standalone `//` comments are allowed outside prompts and literal assets. See [README.md](README.md).

## Language Capabilities That Matter Most
The source language currently supports these major concepts:

- `Struct` declarations for named product types
- regular blocks for pure LLM-generated typed functions
- `Effect` blocks for LLM-generated side-effecting callables that return `unit`
- `Asset` blocks for LLM-generated browser assets (HTML, CSS, JavaScript), declared with a required `@content-type`
  and an optional `@path <dir>` directive; the LLM produces raw content at crystallize time, the linker writes the
  file to disk alongside the binary, and a backend-generated loader reads it at runtime
- `StaticAsset` blocks for hand-authored browser assets that share the on-disk + loader runtime mechanic with
  `Asset` blocks but skip the LLM. The body is indented literal text. Its content is written verbatim to the same `<binary-dir>/<@path>/<name>.<ext>` location
- `Builtin` declarations for capabilities implemented by backend runtime functions
- file-backed web assets exposed as deterministic generated callables
- `Flow` definitions for user-authored executable logic
- fixed-size homogeneous arrays
- typed scalars like `int`, `long`, `float`, `double`, `string`, `bool`, and `unit`
- imports via top-level `@import`, including bundled `std/...` modules
- file-backed `@asset` prelude directives for serving real HTML, CSS, and JavaScript from Formosa; parameterized
  assets support placeholder interpolation
- struct-local `@derives <format> as <encoder>[, <decoder>]` directives for deterministic codec callables; `json`
  is currently the supported format
- flow expressions including nested calls, field access, indexing, `if`, `do`, `loop`, boolean operators, and scalar-literal `match`
- callable tests using flow-style setup plus top-level `expect ...` assertions
- prompt interpolation inside block descriptions via `${input}`, `${input.field}`, and array indexing paths

The important split is:

- blocks/effect blocks/builtins define callable capabilities
- file-backed assets and derived codec functions define compiler-generated pure callables and are not crystallized
- LLM `Asset` blocks are crystallized like fluid blocks but produce raw content rather than backend source; the
  loader function that reads the content from disk is the only backend-specific piece
- flows are the user-written orchestration layer
- builtins are not generated by the LLM; they are bound to backend runtime implementations

Stdlib resources are split by responsibility: importable public modules live under
`modules/core/src/main/resources/stdlib`, while backend-generated bundled artifacts live under backend resource roots
such as `modules/backend-go/src/main/resources/formosa-backends/go/stdlib/bundled`.

## Optional flow verification

`formosa verify file.fz [--flow Name] [--timeout seconds]` checks pure flows after parsing, import resolution and normalization. With no name it selects all resolved flows with postconditions. A focused target must have postconditions. Empty selections, invalid programs, unsupported operations, solver failures, unknown results, timeouts and counterexamples produce exit code 1. Only complete proofs produce exit code 0. The command never initializes a model client, a backend or block storage. Builds do not invoke verification.

### Contract language

- Pure blocks and pure flows accept `@requires` and `@ensures` metadata before the body. Each set of clauses is a conjunction. Omitting preconditions admits all inputs.
- Preconditions refer to inputs. Postconditions may also refer to the output as `result`. Contracted declarations cannot name an input `result`. Local bindings and the declared output label are outside the contract scope.
- Each clause is Boolean. The grammar supports `int`, `long`, `bool`, decimal integers, `true`, `false` and parentheses. From highest to lowest precedence the operators are unary minus, `*`, binary `+` and `-`, signed ordering, `==` and `!=`, `not`, `and`, `or` and right-associative `implies`. Literals take their width from context. Mixing integer widths is an error. Arithmetic wraps at signed 32-bit or 64-bit boundaries.
- `parse` checks contracts and displays them. Each clause retains its own source location. Contract operators are separate from executable flow syntax. Contracts do not enter prompts, tests or block artifact digests.

### Proof boundary

Core owns typed predicates, verification conditions and symbolic execution over `OrderedFlow`. V1 handles scalar bindings, booleans, literals, equality, pure calls and conditional regions including normalized `match` and `do`. It rejects reachable loops, recursion, effects, unsupported types, assets, generated callables and blocks without postconditions. It checks preconditions for satisfiability and proves each call requirement under the current path. It verifies flows with postconditions independently before using their guarantees. Other flows are inlined after checking any requirements.

Block guarantees are assumptions. Reports list every transitively assumed block once. Consistency checks reject contradictory clauses and impossible calls, but cannot establish the existence of a valid implementation for every input. V1 leaves generated implementations and backend lowering outside the proof. See [the composition example](examples/verified-composition.fz) and [the overflow counterexample](examples/verification-overflow.fz).

`modules/verifier-smt` implements the core `Verifier` interface. Its `Z3Toolchain` runs `FORMOSA_Z3_PATH` or `z3` on `PATH` with a default deadline of 10 seconds per query. The encoder uses quantifier-free bitvectors and Booleans. A property holds when the assumptions and its negation are unsatisfiable. Satisfiable queries can yield signed decimal counterexamples.

## Native distribution

The Apple Silicon archive pairs a GraalVM native CLI in `bin/formosa` with a private SDK under
`toolchains/go`. `NativeDistribution` resolves the backend directory from the real executable path,
including when the CLI is symlinked. `GoToolchain` owns tool invocation and isolates packaged builds
from the user's Go configuration, workspace and C compiler. JVM and standalone development builds
continue to use tools on `PATH`. See the [packaging guide](scripts/README.md).

## Behavioral Boundaries And Invariants
When editing this codebase, preserve these core assumptions unless the task is explicitly changing the language/runtime contract:

- Formosa is source-first: `.fz` is the canonical program representation.
- Natural-language block descriptions are semantically meaningful and participate in cache invalidation.
- Block cache keys change when signatures, descriptions, tests, or dependent struct shapes change.
- Only reachable uncached blocks should be regenerated.
- `Main` is the entrypoint flow and drives binary output behavior.
- Flow effects are inferred from callees unless explicitly constrained by `@effects`.
- Effectful flows and effectful blocks are intentionally distinct from pure callables.
- Builtins require declared `@effects`, and the Go backend emits the needed standard-library runtime functions.
- LLM `Asset` blocks accept only the supported content types (`text/html`, `text/css`, `text/javascript`); the
  asset filename and disk layout are deterministic (`<sanitized-name>.<extension>` under the optional `@path`
  directory). At runtime a missing asset file is a fatal error, not a recoverable condition.
- `StaticAsset` blocks share the closed content-type registry and the on-disk layout with `Asset` blocks but never
  invoke the LLM or the CAS; v1 requires an empty parameter list and an indented literal body.
- `StaticAsset` bodies may include `${name()}` references to other asset blocks (StaticAsset or LLM `Asset`); the
  linker resolves each marker against the referenced asset's content before writing the file to disk. Resolution
  is recursive across StaticAssets, opaque for LLM `Asset` content, and rejects unknown names, non-asset targets,
  and cycles with a link-time diagnostic.
- Flow tests are currently limited to pure flows and pure reachable dependencies in V1.
- CLI argument parsing currently supports scalar `Main` inputs, not structs or arrays.
- Runtime builtins use the Go standard library where available. The terminal module includes raw mode and timed key reads.

## Agent Hints
The most useful mental shortcuts for agents working here are:

- If a change affects syntax, inspect `lang/parser/*`, `ProgramDef.scala`, normalization, code generation, and tests together.
- If a change affects execution semantics, inspect both `FlowNormalizer.scala` and the selected backend linker/generator path, not just the parser.
- If a change affects generation behavior, check prompt construction, prompt interpolation, crystallization middleware, cache digests, and stdlib bundling.
- If a change affects builtins or effects, inspect the backend runtime library, linker integration, and `.fz` parsing.
- If a change affects developer-facing behavior, remember the CLI surface is `parse`, `verify`, `test`, `crystallize`, `run`, and `bundle-stdlib`.
