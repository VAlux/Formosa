# Changelog

## 2026-04-02 (2)

### Added native binary build via GraalVM native-image

#### Added
- `project/plugins.sbt` — `sbt-native-image` plugin (0.3.4)
- `scripts/build-native.sh` — three-step build script: fat JAR → native-image agent capture → `sbt nativeImage`; supports `--skip-agent` flag to reuse committed agent config

#### Changed
- `build.sbt` — enabled `NativeImagePlugin`; added `nativeImageGraalHome` (uses running JVM, bypasses coursier auto-download), `nativeImageOutput` (binary at `target/formosa`), and `nativeImageOptions` (`--no-fallback`, `-H:+ReportExceptionStackTraces`, `-H:IncludeResources=wabt/.*`)
- `build.sbt` — removed unused `io.cequence:openai-scala-client` dependency (leftover from WASM pipeline; brought Akka onto the classpath which would have caused native-image analysis failures)

#### Build
```bash
./scripts/build-native.sh              # full build: agent capture + native image
./scripts/build-native.sh --skip-agent # skip agent, use committed config
./target/formosa parse examples/add.md
./target/formosa crystallize examples/add.md
```

Agent-generated reflection/resource config is written to
`src/main/resources/META-INF/native-image/` and picked up automatically by
native-image on subsequent builds. Commit those files to skip the agent step
in CI.

## 2026-04-02

### Replaced WASM pipeline with C/clang pipeline

The entire WASM-based crystallization stack has been replaced with a C/clang pipeline. The core motivation: LLMs reason poorly about WAT stack machine semantics and produced incorrect algorithms consistently (e.g. Fibonacci failed on 10 consecutive runs). LLMs generate C very reliably by comparison, and clang serves as both the verification tool and the final compiler.

#### Removed
- `lang/assembler/WasmAssembler.scala` — WAT→WASM assembler interface
- `lang/assembler/Wat2WasmBundledAssembler.scala` — bundled wabt subprocess wrapper
- `lang/runtime/GraalWasmRunner.scala` — GraalVM Polyglot WASM execution
- `lang/runtime/DagExecutor.scala` — dynamic WASM-based flow execution
- `lang/ast/ASTToolkit.scala` — JSON AST → WAT converter
- `prompt/WatGenerationPrompt.scala` — WAT generation prompts
- `prompt/JsonASTGenerationPrompt.scala` — JSON AST generation prompts
- `http/AstSchema.scala` — JSON schema enforcement for LLM responses
- `src/main/resources/grammar/AST.json` — WAT JSON schema
- `test/ASTToolkitSuite.scala` — AST codegen tests (11 tests, all now obsolete)
- GraalVM polyglot dependencies from `build.sbt`
- JVMCI JVM flags (`-XX:+UnlockExperimentalVMOptions`, `-XX:+EnableJVMCI`) from `build.sbt`

#### Added
- `prompt/CGenerationPrompt.scala` — system/user/retry prompts for C function generation
- `lang/compiler/ClangCompiler.scala` — subprocess wrapper around `clang`; compiles and runs a test harness, captures stdout/stderr, handles missing clang gracefully
- `lang/compiler/CLinker.scala` — generates `main.c` from flow DAG topology (topological sort, extern declarations, argv parsing) and links all block `.c` files into a single native binary

#### Changed
- `lang/FormosaProgramModel.scala` — `Block` now holds `cSource: String` instead of `wat: String` + `wasmBytes: Array[Byte]`; removed unused `Program` case class
- `lang/compiler/Compiler.scala` — trait method replaced: `generateJsonAST` + `generateWAT` → `generateC(block, buildDir)`
- `lang/compiler/LLMCompiler.scala` — rewritten with multi-turn retry loop (up to 3 attempts); on failure feeds the LLM its previous code and the exact clang/harness failure output; sanitizes C output (strips markdown fences, `<think>` tags)
- `lang/compiler/StubCompiler.scala` — updated to implement `generateC`
- `lang/compiler/Crystalliser.scala` — simplified to 20 lines; validation now happens inside `LLMCompiler`; passes `buildDir` through to compiler for artifact writing
- `versioning/cas/CasRepository.scala` — stores `block.c` instead of `block.wat` + `block.wasm`; digest recomputed from C source bytes; `loadC()` replaces `loadWasm()`; history entries updated accordingly
- `versioning/cas/BlockStorage.scala` — updated metadata (removed wabt/GraalVM toolchain fields); `loadC()` wrapper
- `http/OpenAIApiClient.scala` — removed `response_format: json_schema` enforcement from request payload
- `http/AzureOpenAIApiClient.scala` — same: removed `response_format` JSON schema field
- `prompt/FormosaPrompt.scala` — replaced `watScalar(t)` with `cType(t)` mapping Formosa types to C types (`i32→int32_t`, `i64→int64_t`, `f32→float`, `f64→double`)
- `Core.scala` — removed `assembler`, `dagExecutor`, `blockExecutionCache`; added `cLinker`; promoted `formosaBaseDir` to `val`
- `Main.scala` — `crystallize` mode now links all flows into native binaries after crystallizing blocks; `run` mode executes the pre-built binary as a subprocess and accepts positional flow input arguments from the CLI

#### New pipeline
```
BlockDef → LLM → C function → clang test harness → verify examples
         → retry with failure details if wrong (up to 3 attempts)
         → store block.c in CAS

All blocks + Flow → CLinker (topological sort → main.c) → clang → native binary
```

#### Multi-turn retry loop
When example validation fails, the full failure output (stderr + stdout from the test harness) is appended to the conversation as a user message alongside the previous code. The LLM self-corrects in subsequent attempts.

#### Binary accepts arguments from argv
The generated `main.c` parses flow inputs from positional command-line arguments using `atoi`/`atoll`/`atof`. A usage message is printed if the wrong number of arguments is provided.

```bash
sbt "run crystallize examples/fib.md"   # crystallize blocks + link binary
sbt "run run examples/fib.md 10"        # run with n=10
.formosa/build/main 10                  # run binary directly
```

#### Build artifacts
When `debug.build-artifacts: true` is set in `.formosa/config.yaml`, the following are written to `.formosa/build/`:
- `{blockName}.c` — generated C source
- `{blockName}_harness.c` — validation test harness (written on successful attempt)
- `{flowName}_main.c` — generated flow entry point
- `{flowName}` — linked native binary

### Added logging throughout crystallization
Key events now logged with bracketed prefixes:
- `[crystallise]` — block start (signature, example count), artifact path, line count on completion
- `[llm]` — request sent (attempt N/max), lines received, retry decision
- `[validate]` — harness compilation start, pass (✓ with example count), fail (✗ with stderr/stdout), harness artifact path
- `[link]` — flow linking start (block count), binary path on success

### Added `TODO.md`
Tracks future work. Current entry:
- **WASM compilation target via clang**: add `--target wasm` flag to `crystallize` that compiles each block to `.wasm` using `clang --target=wasm32-unknown-unknown --nostdlib`. Block C sources require no changes as they are already free of I/O.
