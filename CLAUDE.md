# CLAUDE.md

This file provides guidance to Claude Code when working in this repository.

Core Formosa purpose, language capabilities, invariants, and agent hints live in [CAPABILITIES.md](CAPABILITIES.md).
Keep that file as the canonical shared context when language or runtime behavior changes.

## Current Backend

Formosa is a markdown-first language and compiler. Markdown programs are parsed into typed structs, blocks, builtins,
generated callables, and ordered flows. Fluid blocks are crystallized by an LLM into Go functions, validated with Go
test harnesses, cached in the CAS as `block.go`, and linked with generated Go flow/runtime sources into a native binary.

The C/clang backend, C templates/fragments, and packaged runtime provider manifests have been removed. Runtime builtins
are emitted by `runtime/GoRuntimeLibrary.scala` using the Go standard library.

## Commands

```bash
sbt compile
sbt test
sbt "testOnly ParserSuite"
sbt "run parse examples/add.md"
sbt "run crystallize examples/add.md"
sbt "run run examples/add.md 10 20"
sbt assembly
```

Do not run any `crystallize` command unless the user explicitly asks for that exact command in the current turn.
Crystallization may call configured model providers.

## Key Areas

- `src/main/scala/lang/parser/` parses markdown and validates language semantics.
- `src/main/scala/prompt/GoGenerationPrompt.scala` builds LLM prompts for Go functions.
- `src/main/scala/lang/FormosaGoTypeMapping.scala` maps Formosa names, types, and literals to Go.
- `src/main/scala/lang/compiler/GoToolchain.scala` wraps all Go tool execution, including `go build`, `gofmt`,
  and validation harness execution.
- `src/main/scala/lang/compiler/FlowGoSourceGenerator.scala` and `StructuredFlowGoGenerator.scala` emit Go flows.
- `src/main/scala/lang/source/SourceTemplateEngine.scala` renders Go files for assets, main, flows, output, and types.
- `src/main/scala/lang/source/serialization/GoJsonSerialization.scala` emits JSON derived callables.
- `src/main/scala/runtime/GoRuntimeLibrary.scala` emits Go stdlib-backed runtime builtin functions.
- `src/main/resources/stdlib/` contains importable stdlib markdown and bundled pure block `.go` artifacts.

## Local Execution Notes

Generated programs assume `go` and `gofmt` are available on `PATH`. Flow tests, block validation, linking, formatting
checks, and `crystallize` invoke Go tools through `GoToolchain`; do not spawn `go` or `gofmt` directly elsewhere.
