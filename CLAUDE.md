# CLAUDE.md

This file provides guidance to Claude Code when working in this repository.

Core Formosa purpose, language capabilities, invariants, and agent hints live in [CAPABILITIES.md](CAPABILITIES.md).
Keep that file as the canonical shared context when language or runtime behavior changes.

## Current Backend

Formosa is a plain-text language and compiler. Formosa programs are parsed into typed structs, blocks, builtins,
generated callables, and ordered flows. Fluid blocks are crystallized by an LLM into Go functions, validated with Go
test harnesses, cached in the CAS as `block.go`, and linked with generated Go flow/runtime sources into a native binary.

The C/clang backend, C templates/fragments, and packaged runtime provider manifests have been removed. Runtime builtins
are emitted by `runtime/GoRuntimeLibrary.scala` using the Go standard library.

## Commands

```bash
sbt compile
sbt test
sbt "testOnly ParserSuite"
sbt "run parse examples/flow.fz"
sbt "run crystallize examples/flow.fz"
sbt "run run examples/flow.fz 10 20"
sbt assembly
```

Do not run any `crystallize` command unless the user explicitly asks for that exact command in the current turn.
Crystallization may call configured model providers.

## Key Areas

- `modules/core/src/main/scala/lang/parser/` reads .fz files and validates language semantics.
- `modules/core/src/main/resources/stdlib/` contains importable .fz modules.
- `modules/backend-go/src/main/scala/backend/go/` contains prompting, lowering and Go runtime generation.
  Use `compiler/GoToolchain.scala` in that directory for all Go tool invocations.
- `modules/backend-go/src/main/resources/formosa-backends/go/stdlib/bundled/` holds prebuilt stdlib sources.
- `modules/cli/` contains CLI commands and backend registration.

## Local Execution Notes

Generated programs assume `go` and `gofmt` are available on `PATH`. Flow tests, block validation, linking, formatting
checks, and `crystallize` invoke Go tools through `GoToolchain`; do not spawn `go` or `gofmt` directly elsewhere.
