    Plan: Replace WASM Pipeline with C/clang Pipeline

     Context

     The current crystallization pipeline (LLM → JSON AST → WAT → wabt/WASM → GraalWasm) is unreliable
     because LLMs reason poorly about stack machine semantics. Replacing the target with C solves this:
     LLMs generate C very reliably, clang provides both verification (compile + run test harness) and final
     compilation, and the result is a single native binary with no JVM/WASM runtime needed at execution time.

     New pipeline:
     BlockDef → LLM → C function → clang test harness → verify examples (retry ≤3 with feedback)
              → store block.c in CAS

     All blocks + Flow → CLinker.generateMain → clang link → .formosa/build/{flowName} (native binary)

     ---
     Files to Delete

     ┌──────────────────────────────────────────────────────────────┬────────────────────────────────────────────────────────────────────────┐
     │                             File                             │                                 Reason                                 │
     ├──────────────────────────────────────────────────────────────┼────────────────────────────────────────────────────────────────────────┤
     │ src/main/scala/lang/assembler/WasmAssembler.scala            │ WAT→WASM interface gone                                                │
     ├──────────────────────────────────────────────────────────────┼────────────────────────────────────────────────────────────────────────┤
     │ src/main/scala/lang/assembler/Wat2WasmBundledAssembler.scala │ wabt subprocess gone                                                   │
     ├──────────────────────────────────────────────────────────────┼────────────────────────────────────────────────────────────────────────┤
     │ src/main/scala/lang/runtime/GraalWasmRunner.scala            │ GraalVM WASM execution gone                                            │
     ├──────────────────────────────────────────────────────────────┼────────────────────────────────────────────────────────────────────────┤
     │ src/main/scala/lang/runtime/DagExecutor.scala                │ dynamic WASM flow execution gone; topology logic replicated in CLinker │
     ├──────────────────────────────────────────────────────────────┼────────────────────────────────────────────────────────────────────────┤
     │ src/main/scala/lang/ast/ASTToolkit.scala                     │ JSON AST → WAT converter gone                                          │
     ├──────────────────────────────────────────────────────────────┼────────────────────────────────────────────────────────────────────────┤
     │ src/main/scala/prompt/WatGenerationPrompt.scala              │                                                                        │
     ├──────────────────────────────────────────────────────────────┼────────────────────────────────────────────────────────────────────────┤
     │ src/main/scala/prompt/JsonASTGenerationPrompt.scala          │                                                                        │
     ├──────────────────────────────────────────────────────────────┼────────────────────────────────────────────────────────────────────────┤
     │ src/main/scala/http/AstSchema.scala                          │ JSON schema enforcement gone                                           │
     ├──────────────────────────────────────────────────────────────┼────────────────────────────────────────────────────────────────────────┤
     │ src/main/resources/grammar/AST.json                          │                                                                        │
     ├──────────────────────────────────────────────────────────────┼────────────────────────────────────────────────────────────────────────┤
     │ src/test/scala/ASTToolkitSuite.scala                         │                                                                        │
     └──────────────────────────────────────────────────────────────┴────────────────────────────────────────────────────────────────────────┘

     ---
     Files to Create

     src/main/scala/prompt/CGenerationPrompt.scala

     object CGenerationPrompt extends FormosaPrompt:
       def renderSystem: String  // instruct LLM to output only a C function (no includes, no main, no fences)
       def renderUser(block: BlockDef): String   // block spec + required signature + examples as comments
       def renderRetry(failedCode: String, failures: String): String  // previous code + failure output

     src/main/scala/lang/compiler/ClangCompiler.scala

     object ClangCompiler:
       final case class CompileResult(exitCode: Int, stdout: String, stderr: String):
         def succeeded: Boolean = exitCode == 0

       // Writes block.c + harness.c to temp dir, compiles with clang, runs binary, cleans up
       def compileAndRun(blockSource: String, harness: String, clangPath: String = "clang"): CompileResult

     src/main/scala/lang/compiler/CLinker.scala

     class CLinker(clangPath: String = "clang"):
       // Generates main.c from flow topology + links all block .c files → native binary
       def link(flow: Flow, blockDefs: Map[String, BlockDef],
                blockSources: Map[String, String], flowInputs: Map[String, String],
                outputDir: Path, binaryName: String): ClangCompiler.CompileResult

       private def generateMainC(...): String   // topological sort → extern decls + wire assignments + printf
       private def topologicalOrder(flow: Flow): List[String]  // simple worklist over wire deps

     ---
     Files to Modify

     src/main/scala/lang/FormosaProgramModel.scala

     - Change Block(definition, wat: String, wasmBytes: Array[Byte]) → Block(definition, cSource: String)
     - Delete Program case class (only used by DagExecutor)

     src/main/scala/lang/compiler/Compiler.scala (trait)

     - Replace generateJsonAST + generateWAT with single: def generateC(block: BlockDef)(using ExecutionContext): Future[String]

     src/main/scala/lang/compiler/LLMCompiler.scala — full rewrite

     generateC(block):
       build Seq[ChatMessage](system, user) from CGenerationPrompt
       loop up to 3 attempts:
         raw = client.complete(messages, temperature=0.2)
         code = sanitizeC(raw)    // strip ```c fences, <think> tags
         harness = buildValidationHarness(block, code)
         result = ClangCompiler.compileAndRun(code, harness)
         if result.succeeded → return code
         else append [assistant(code), user(renderRetry(code, failures))] and retry
       sys.error after max attempts

     buildValidationHarness(block, code):
       emits: #include <stdint.h/stdio.h/stdlib.h>
              forward-declare the function
              main() with one assertion block per example using printf on failure + exit(1)
     Type helpers: cType(t), formatSpecifier(t), jsonToCLiteral(tpe, v), sanitizeName(name)

     src/main/scala/lang/compiler/StubCompiler.scala

     - Implement generateC returning a trivially correct C function (e.g. return a + b; for two i32 inputs)

     src/main/scala/lang/compiler/Crystalliser.scala — full rewrite

     def crystallise(blockDef, compiler, buildDir?): Future[Block] =
       compiler.generateC(blockDef).map { cSource =>
         buildDir.foreach(writeString(s"${name}.c", cSource))  // debug artifact
         Block(blockDef.copy(state = Crystallized), cSource)
       }
     (Validation now happens inside compiler.generateC; remove asm parameter entirely)

     src/main/scala/versioning/cas/CasRepository.scala

     - commit: write block.c instead of block.wat + block.wasm
     - loadC(ref): String replaces loadWasm(ref): Array[Byte]
     - Digest: sha256(normalizeBlock(blockDef) ++ cSource.getBytes("UTF-8")) — drop WAT/WASM bytes
     - appendHistory: "c" -> Obj("size" -> ..., "sha256" -> ...) replaces "wat" + "wasm" fields

     src/main/scala/versioning/cas/BlockStorage.scala

     - loadC(versionRef): Option[String] replaces loadWasm
     - Update metadata snapshot (remove wabt/graalvm toolchain fields)

     src/main/scala/http/OpenAIApiClient.scala

     - Remove private val astSchema = AstSchema.value
     - Remove "format" key (json_schema enforcement) from the request payload

     src/main/scala/http/AzureOpenAIApiClient.scala

     - Same: remove astSchema field and "response_format" key from payload

     src/main/scala/prompt/FormosaPrompt.scala

     - Replace watScalar(t) with cType(t): i32→int32_t, i64→int64_t, f32→float, f64→double

     src/main/scala/Core.scala

     - Remove: assembler, dagExecutor, blockExecutionCache
     - Add: val cLinker = CLinker()
     - Promote formosaBaseDir from private val to val (needed by Main)
     - Keep: casRepository, blockStorage, compiler

     src/main/scala/Main.scala

     crystallize mode:
     for each blockDef: crystallise → storeBlock → accumulate Block list
     for each flow:
       cLinker.link(flow, blockDefs, blockSources, flowInputs, buildDir, flowName.toLowerCase)
       → prints binary path on success
     Hard-code flowInputs = Map("a" → "10", "b" → "20") for now (same as current hard-coded inputs)

     run mode:
     parseProgramDef → find MAIN flow → execute binary at .formosa/build/main via subprocess → print stdout

     build.sbt

     - Remove: "org.graalvm.polyglot" % "polyglot" and "org.graalvm.polyglot" % "wasm"
     - Remove JVM flags: -XX:+UnlockExperimentalVMOptions, -XX:+EnableJVMCI
     - Keep: --enable-native-access=ALL-UNNAMED (still needed for oshi-core in tests)

     ---
     Implementation Order

     1. Modify FormosaProgramModel.scala + Compiler.scala (breaks everything downstream intentionally)
     2. Delete all 10 files listed above
     3. Modify OpenAIApiClient.scala + AzureOpenAIApiClient.scala (remove schema)
     4. Modify FormosaPrompt.scala (cType); create CGenerationPrompt.scala
     5. Create ClangCompiler.scala; create CLinker.scala
     6. Rewrite LLMCompiler.scala; rewrite StubCompiler.scala
     7. Rewrite Crystalliser.scala
     8. Modify CasRepository.scala + BlockStorage.scala
     9. Modify Core.scala + Main.scala
     10. Modify build.sbt
     11. sbt compile → fix residual type errors; sbt testOnly ParserSuite → must stay green

     ---
     Edge Cases

     - Invalid C identifiers: sanitizeName replaces [^a-zA-Z0-9_] with _; apply in all prompt/harness/linker code
     - Duplicate sanitized names: detect post-sanitization and throw a clear error before LLM call
     - Missing clang: catch IOException from Process and surface as "clang not found on PATH"
     - Zero examples: generate a harness that just compiles and links (no assertions); vacuously passes
     - Float comparison: use exact != for now (parity with current result == ex.value); tolerance is a follow-up

     ---
     Verification

     sbt compile                              # must succeed with no errors
     sbt testOnly ParserSuite                 # all 24 tests must pass (parser unchanged)
     sbt "run crystallize examples/fib.md"   # LLM → C → clang verify → CAS → binary at .formosa/build/main
     sbt "run run examples/fib.md"           # executes .formosa/build/main → prints fib result
     ls .formosa/sha256/*/*/                  # must contain block.c + metadata.json (no .wat or .wasm)
     ls .formosa/build/                       # must contain the linked binary