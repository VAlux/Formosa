# Repository Guidelines

## Core Context
Shared system purpose, language capabilities, invariants, and agent-oriented guidance live in [CAPABILITIES.md](CAPABILITIES.md).

There does not appear to be a native include/import mechanism for `AGENTS.md`, so keep that file as the canonical shared context and update it alongside language/runtime capability changes.

## Project Structure & Module Organization
The build is split into `modules/core`, `modules/backend-go`, and `modules/cli`. Core contains the parser, semantic model, backend contracts, HTTP clients, orchestration, generic stdlib markdown, and content-addressed block storage. The Go backend contains Go prompting, generation, validation harnesses, toolchain calls, runtime emission, and Go bundled stdlib artifacts. CLI contains the executable command surface and backend registration. Tests live beside each module under `src/test/scala`. Use `examples/*.md` for executable sample programs and `scripts/build-native.sh` for GraalVM packaging.

All Scala code and tests that invoke Go tools must go through `modules/backend-go/src/main/scala/backend/go/compiler/GoToolchain.scala`,
including `go build`, validation harness execution, `gofmt`, and future Go tool calls. Do not spawn `go` or `gofmt`
directly from other compiler, runtime, CLI, or test code.

## Build, Test, and Development Commands
Use SBT from the repository root:

- `sbt compile` compiles the Scala 3 project.
- `sbt test` runs all MUnit suites.
- `sbt "testOnly ParserSuite"` runs one focused suite.
- `sbt "run parse examples/add.md"` parses a sample program.
- `sbt "run crystallize examples/add.md"` generates, validates, and links a program.
- `sbt "run run examples/add.md 40 2"` executes the already-built `.formosa/build/go/main` binary for the default Go backend.
- `sbt assembly` builds the fat JAR.
- `./scripts/build-native.sh --skip-agent` builds the native binary using committed GraalVM config.

Hard rule for agents: do not run any `crystallize` command unless the user explicitly asks you to run that exact
command in the current turn. Parsing is acceptable for verification; crystallization may call configured model
providers and must not be attempted autonomously.

## Coding Style & Naming Conventions
Follow Scala 3 significant indentation and keep formatting compatible with `.scalafmt.conf`: max column `120`, Scala 3 dialect. Prefer small, composable objects and descriptive package names. Use `UpperCamelCase` for types and suite files, `lowerCamelCase` for methods and vals, and keep CLI verbs aligned with existing commands like `parse`, `test`, and `crystallize`.

## Testing Guidelines
Tests use MUnit (`*Suite.scala`) and should sit beside related behavior in `src/test/scala`. Name test cases by observable behavior, for example `test("parses block name")`. Add parser/compiler regression tests for language changes and CLI tests for command behavior. Run `sbt test` before opening a PR; use `testOnly` while iterating.

## Commit & Pull Request Guidelines
Recent history favors short, imperative, scope-specific subjects such as `Parser code decomposition` and `fix for cli calls, logic improved`. Keep commit titles brief and descriptive; separate refactors from behavior changes. PRs should summarize the user-visible language or runtime impact, list the verification commands you ran, and include a sample markdown program or terminal output when CLI behavior changes.

## Configuration & Artifacts
Local execution uses `.formosa/config.yaml` plus environment variables like `OPENAI_API_KEY`, `OPENAI_BASE_URL`, and `OPENAI_MODEL`. The backend defaults to `go` via `backend.language`. Do not commit secrets. Generated runtime and cache artifacts live under `.formosa/`; commit native-image config under `modules/cli/src/main/resources/META-INF/native-image/` only when packaging behavior changes.
