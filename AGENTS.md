# Repository Guidelines

Guidance for all coding agents working in this repository. `CLAUDE.md` only imports this file, so make changes here.

## Core Context

Formosa compiles typed flows, builtins and static assets to native executables. Effects are inferred from calls and checked against explicit `@effects` declarations.

Shared system purpose, language capabilities, invariants, and agent hints live in [CAPABILITIES.md](CAPABILITIES.md).
Keep that file as the canonical shared context and update it when language or runtime behavior changes.

## Hard Rules

- Do not run any `crystallize` command unless the user explicitly asks for that exact command in the current turn.
  Use `formosa build` to compile source directly.
- All Scala code and tests that invoke Go tools must go through
  `modules/backend-go/src/main/scala/backend/go/compiler/GoToolchain.scala`. This covers `go build`, flow tests, linking, `gofmt`, and future Go tool calls. Do not spawn `go` or `gofmt` directly elsewhere.
- Do not commit secrets.

## Project Structure

- `modules/core/` contains the parser, semantic model, backend contracts and orchestration.
  - `src/main/scala/lang/parser/` reads `.fz` files and validates language semantics.
  - `src/main/resources/stdlib/` contains importable `.fz` modules.
- `modules/backend-go/` contains the Go backend.
  - `src/main/scala/backend/go/` contains lowering, validation harnesses, toolchain calls, and runtime
    generation. `runtime/GoRuntimeLibrary.scala` emits runtime builtins using the Go standard library.
- `modules/verifier-smt/` proves contracts with Z3. `modules/verifier-antt/` checks explicit proofs with AnTT.
- `modules/cli/` contains CLI commands and backend registration.
- `examples/` contains practical programs and language showcases, not single-feature snippets.
- `editors/` contains the Tree-sitter grammar and the Zed and Neovim support.
- `scripts/` contains native build, packaging, and install scripts. See [scripts/README.md](scripts/README.md).

The C/clang backend, C templates/fragments, and packaged runtime provider manifests have been removed.

## Commands

Run SBT from the repository root. CLI commands run through SBT and Go-backed tests need `go` and `gofmt` on `PATH`, and
proofs need `z3`. The installed `formosa` CLI includes its own Go and Z3, so use it for examples without checking for either.

```bash
sbt compile
sbt test                                 # all MUnit suites
sbt "testOnly ParserSuite"               # one focused suite
sbt "run parse examples/calculator.fz"
sbt "run build examples/calorie-goal.fz"
sbt "run run examples/calorie-goal.fz 70 170 1.5 500"  # runs the already-built .formosa/build/go/main
sbt assembly                             # fat JAR
./scripts/build-native.sh --skip-agent   # native binary using committed GraalVM config
```

## Coding Style

Follow Scala 3 significant indentation and keep formatting compatible with `.scalafmt.conf` (max column 120, Scala 3
dialect). Prefer small, composable objects and descriptive package names. Use `UpperCamelCase` for types and suite
files, `lowerCamelCase` for methods and vals, and keep CLI verbs aligned with existing commands like `parse`, `test`,
and `build`.

## Testing

Tests use MUnit (`*Suite.scala`) and live beside each module under `src/test/scala`. Name test cases by observable
behavior, for example `test("parses flow name")`. Add parser/compiler regression tests for language changes and CLI
tests for command behavior. Use `testOnly` while iterating and run `sbt test` before opening a PR.

## Commits & Pull Requests

Use short, imperative, scope-specific commit subjects. Separate refactors from behavior changes. PRs should summarize
the user-visible language or runtime impact, list the verification commands you ran, and include a sample `.fz` program
or terminal output when CLI behavior changes.

## Versioning & Releases

Formosa versions have four numeric parts, such as `0.0.1.0`. Git tags add a `v` prefix. The npm and Zed packages under
`editors/` keep their own three-part versions.

For a release, update the version in `build.sbt` and the JAR name in `scripts/build-native.sh`, add a `CHANGELOG.md`
section, then push an annotated tag with the release notes as its message. The tag triggers the Native release workflow,
which publishes a public GitHub Release. Do not push a version tag unless the user asks for a release.

## Configuration & Artifacts

Local execution can use `.formosa/config.yaml`. The default backend is Go. Build output and snapshots live under
`.formosa/`. Commit native-image config under `modules/cli/src/main/resources/META-INF/native-image/` only when
packaging behavior changes.
