# Changelog

## Unreleased

- **Breaking.** Replace natural-language `block` and `effect` declarations with executable flows. Effects propagate
  through calls. An explicit `@effects` list must match the inferred effects. Use `static asset` or `@asset` for web content.
- **Breaking.** Build from source with `formosa build`. Remove `crystallize`, `implement`, `bundle-stdlib`, model settings
  and the block store. Old artifacts are ignored. Recreate impact snapshots with `formosa snapshot` after migrating.

- Build pages from typed templates. `asset card(title: string) -> html` has the template as its body, and `{{ title }}` escapes
  text for its place in the page. `parse` rejects places where that isn't enough, such as styles and `on*` attributes, at the line
  of the placeholder. Links with an unsafe scheme become `#`
- Insert `html` and `list<html>` values, numbers and Booleans into templates
- Include a static asset in a template or another static asset with `{{ styles() }}`
- Read static assets in flow tests, and declare `-> html` for those with HTML content
- Render the [todo list](examples/http-todo.fz) example on the server, with forms instead of a script
- **Breaking.** `httpSendHtml` takes `html`. Use a template, an HTML static asset with `-> html`, or `trustedHtml(text)`
- **Breaking.** `@asset` HTML files with inputs return `html` instead of `string`
- **Breaking.** Remove `{{{ value }}}`. Give the value the type `html`
- **Breaking.** Write `{{ name() }}` instead of `${name()}` to include a static asset
- **Breaking.** Static assets are part of the binary. Remove `@path`
- **Breaking.** `html`, `trustedHtml` and `htmlText` are reserved names

- Write a flow or struct once for many types, as in `flow firstOr<T>(items: list<T>, fallback: T) -> item: T` and
  `struct Pair<A, B>`. Calls need no types, and a call whose type lacks an operator that the flow uses is an error at that line
- Give a flow a function, as in `count(scores, x => x > limit)` or `count(scores, isEven)`. Its effects belong to the caller
- Compare structs, arrays and lists with `==` and `!=` in flows

- Sort a list with `entries.sortBy(e => -e.score)`. A key is a number or string, and items with equal keys keep their order
- Order strings with `<`, `<=`, `>` and `>=`, by Unicode code point

- Give a file its own names with `@module timers`, and write `timers.start(plan)` in files that import it. Structs, enums and
  constants get the prefix too. Files without `@module` work as before
- Include a static asset from a module with `{{ pages.styles() }}`
- Hide helpers from other files with `private flow`
- Count the characters of a text with `strings.length(text)` from `std/strings.fz`, the first library file with a module name

- Check the type of every expression in `parse`, and report all mistakes at once with their lines. Before, many appeared only
  when building or testing, at the wrong line or as a Go error
- Write the type of a local value with `names: list<string> = []` or `var total: long = 0`
- Call flows and use structs that are declared later in the file
- **Breaking.** A mistake in a flow that `Main` doesn't use stops a build
- **Breaking.** A call with too many arguments is an error. The extra ones were dropped before
- **Breaking.** A `case` that can never match is an error, such as `case 1.5` for an `int`
- **Breaking.** A struct value that fits several structs needs a written type
- Fix two test statements that each use a `loop` with the same name, and constant arithmetic that didn't fit an `int` in tests
- Count through whole numbers with `for x in 0..10:`. The upper bound is excluded, and both bounds are `int` or `long`
- Add lists of any length with `list<int>`. A literal such as `[1, 2]` becomes a list where one is expected, and
  `list<int>[1, 2]` always is one. Join lists with `+`, read them with `xs[0]` and `xs.length`, and use `map`, `filter`,
  `fold`, `take` and `drop`. Lists work in structs, flows, tests and derived JSON
- Go through the items of a list or array with `for x in xs:`
- Read the size of an array with `.length`
- Add a [leaderboard](examples/leaderboard.fz) example that keeps the ten best scores in a file
- Accept `_ = call()` inside `while` and `if` in test bodies
- Keep the [focus timer](examples/focus-timer/main.fz) rules and drawing in flows

## v0.0.1.5 — 2026-12-25

- Join strings with `+`, and put values into text with `f"{won} won of {played}"`. Braces accept any expression that gives a
  number, Boolean or string. Plain strings keep `{` and `${` unchanged
- Ignore `:=`, `then`, `else` and `:` inside strings when reading a statement, conditional or `case`
- Name a number, string or Boolean with `const Limit = 28000`, and use it in flows, contracts and tests, including through
  imports
- Add a [console pong](examples/console-pong/README.md) example with a computer player, proven movement rules and a verified block
- **Breaking.** Remove `schemaVersion` from JSON output. Every `report --json` now has the same layout, with `export` set to
  `null` unless you use `--export`
- Tell agents that packaged Formosa includes Go and Z3, so they don't look for them first
- Fix `:=`, `while` and `if` in test bodies. `expect` read the first value, so a wrong test could pass. Tests may now fail
  that passed before
- Report an output of the wrong type when parsing, instead of as a Go error
- Report an array index out of range with its Formosa source line, and restore the terminal after any runtime failure
- Create `.formosa/config.yaml` only in `crystallize`, so commands such as `parse` and `test` no longer write files
- Accept lines that start with `then` or `else` inside brackets in the editor grammar

## v0.0.1.4 — 2026-12-25

- Add `formosa implement`, which lists blocks that need code, then checks and stores code you or an agent wrote. It never
  calls a model
- Keep earlier implementations of a block, so undoing an edit doesn't need a new one
- Keep every stored block when several Formosa commands run at the same time
- Reject a block with the wrong Go signature even if it has no tests, and stop block tests after 60 seconds
- Write arithmetic and comparisons in flows with `+`, `-`, `*`, `/`, `%`, `==`, `!=`, `<`, `<=`, `>` and `>=`. The verifier
  understands all of them except `/` and `%`, so proofs no longer need helper blocks for arithmetic
- Use `if condition:` with optional `else if` and `else:` as a statement. Updates with `:=` reach the code after it
- Nest `while` loops, and update variables from inside nested blocks
- Continue an expression on the next line inside parentheses. Errors point to the line that contains the problem
- Allow bindings that are never used. They used to fail in the Go build
- Report a `:=` that changes the type of a variable
- Copy a struct with some fields changed, as in `{timer with paused: true}`
- Compare enums with `==` and `!=` in flows. Operand type errors point to the source line
- In a test, `expect a == b and c` now means `(a == b) and c`. Before, it compared `a` with `b and c`
- Add `formosa build`, which links a program from cached and bundled blocks and never calls a model
- Show actual and expected values when a test comparison fails
- Add `std/foundation/long.fz` and text functions such as `intToString`, `padLeft`, `lineCount` and `lineAt`. Importing
  `std/foundation.fz` includes both, so a program that already defines one of these names must rename its own
- Add `terminalSize` and `formatLocalTime`
- Support `\r` and `\uXXXX` in strings. Unknown escapes such as `\q` are now errors
- Let integer literals fill `long`, `float` and `double` parameters and fields, and `long` comparisons. Decimal literals can
  fill `float`
- **Breaking.** Remove the standard library functions that operators replace: `inc`, `dec`, `add`, `sub`, `mul`, `div`,
  `mod`, `eq`, `neq`, `lt`, `lte`, `gt`, `gte`, their `long` versions, `eqString`, `neqString` and `isEmptyString`
- Allow `Main` inputs that are never used. They used to fail in the Go build
- Leave the full-screen view and show the cursor when Ctrl-C stops a program in raw mode
- Rewrite the examples with operators, struct updates and statement `if`. The focus timer no longer needs a model or shell
  commands
- Restore the terminal when a program in raw mode is stopped by Ctrl-C or a termination signal
- Keep `nowMs` moving forward when the system clock changes
- Deliver long terminal writes in full while raw mode is on. Output beyond about 1 KB could be cut off

## v0.0.1.3 — 2026-12-25

- Connect `formosa run` to the terminal so programs can read input and show output as they run. Program output now goes
  straight to standard output without the `[run] output:` prefix
- Add a full-screen [focus timer](examples/focus-timer/README.md) example

## v0.0.1.2 — 2026-12-24

- Print the installed version with `formosa --version`

## v0.0.1.1 — 2026-12-24

- Support macOS 13.3 and later. The `v0.0.1.0` compiler targeted macOS 15
- Stop the installer with a clear message on older macOS versions

## v0.0.1.0 — 2026-12-24

The first published package. Versions use four numeric parts.

### Verification and tooling

- Prove flow contracts with `formosa verify` and the bundled Z3 solver, including loops, recursion and array bounds
- Prove generated blocks with `formosa crystallize --verified`
- Show guarantees and assumptions with `formosa report`
- Preview the effect of source changes offline with `formosa snapshot` and `formosa impact`
- Export a flow as a Go package with `formosa export`
- Use enums, membership checks and multiline struct and array literals
- Install the agent skill with `formosa install-skill`
- Highlight `.fz` files in Zed and Neovim

### Native compiler for Apple Silicon

The macOS arm64 package includes a native Formosa compiler and a private Go 1.26 SDK.
The installer verifies the archive checksum and installs under the current user's home directory.

### Breaking change to Formosa source files

Programs and imports now use UTF-8 `.fz` files. Lowercase declarations, indented bodies and named tests
replace Markdown headings, bullets and fences.

## 2026-05-14

### StaticAsset inline asset references

Static asset bodies can now reference other asset blocks via `${name()}` placeholders. At link time, before the
asset content is written to disk, each marker is replaced with the referenced asset's content: another StaticAsset's
literal body (recursively expanded) or an LLM Asset's crystallized output. The resulting on-disk file is fully baked
— there is no runtime template engine in the loader, and the existing loader contract is unchanged.

#### Added
- `lang.compiler.AssetInliner` performs DFS-based reference expansion with cycle detection and clear error messages
  for unknown names, non-asset targets, and self-references
- `${\s*<ident>\s*\(\s*\)\s*}` placeholder grammar in StaticAsset bodies; markers without parens (e.g. `${color}`)
  are left as literal text so CSS custom properties and JS template literals are unaffected
- `AssetInlinerSuite` covers two-asset references, transitive expansion, multiple references in one body, whitespace
  tolerance, cycle / self-reference / unknown / non-asset errors, and the invariant that LLM asset content is treated
  as opaque (its own `${...}` markers are not re-scanned)

#### Changed
- `AssetWriter.writeAssets` now runs `AssetInliner.expand(...)` before the file-write loop and writes the resolved
  content; existing single-asset programs are unaffected (no references → identity pass)

#### Verification
```bash
sbt test
# Passed: 264 total
```

### Static asset blocks

Programs can now declare an LLM-free sibling of `### Asset:` blocks. A `### StaticAsset:` block carries the same
`@content-type` (required) and `@path` (optional) directives, but its body is a single fenced code block whose
content is written verbatim to disk alongside the binary. The runtime mechanic is identical to LLM asset blocks —
the backend-generated loader function reads the file at request time — but the crystallization step is a pure
parser-time pass: no LLM call, no CAS entry, no token usage. Use cases: hand-tuned CSS/JS/HTML snippets that fit in
the program markdown and don't benefit from LLM generation.

#### Added
- `BlockKind.StaticAsset(contentType, outputPath, content)` discriminator with a shared
  `BlockKind.assetTarget(kind): Option[(AssetContentType, String)]` accessor reused by asset-placement and loader
  emission paths
- `### StaticAsset: name() -> body: string` heading kind with `@content-type` (required) and `@path` (optional);
  v1 enforces an empty parameter list and a single fenced code block in the body
- per-content-type fenced language-tag validation via `AssetContentType.languageTags`: `html` for `text/html`,
  `css` for `text/css`, `js`/`javascript` for `text/javascript`; missing or mismatched tags emit parser diagnostics
- `Crystalliser` short-circuit branch for static assets that produces a `GeneratedArtifact` directly from the
  parser's literal body without invoking the backend compiler or `BlockStorage`; reported as `Bundled` in the run
  summary
- parser tests covering happy-path, multiple language tags, empty parameter enforcement, missing-fence diagnostic,
  missing-tag diagnostic, mismatched-tag diagnostic, multiple-fences diagnostic, and unsupported-content-type
  diagnostic; digest test asserting the static-asset content participates in `defDigest`

#### Changed
- `AssetWriter.isAsset` now matches anything `BlockKind.assetTarget` resolves, so the existing link-time
  placement loop covers both `Asset` and `StaticAsset` without further branching
- `GoBackend.assetLoaderArtifact` uses `BlockKind.assetTarget` instead of pattern-matching `Asset` directly, so the
  Go loader is emitted identically for either kind
- `LLMCompiler.generate` fails fast with a clear message if a `StaticAsset` block somehow reaches the backend
  compiler (it should be intercepted upstream by the Crystalliser)

#### Verification
```bash
sbt compile
# Passed

sbt test
# Passed: 253 total
```

### LLM-generated asset blocks

Programs can now declare browser assets directly in markdown as `### Asset:` blocks instead of pointing at hand-written
files via `@asset` prelude directives. Each asset block crystallizes through the LLM into raw content (HTML, CSS, or
JavaScript), is cached in the CAS like any other block, and is written to disk by the linker alongside the binary. At
runtime a backend-generated loader reads the file and returns the content; the asset filename is
`<sanitized-name>.<ext>` and the optional `@path <dir>` directive places it under a subdirectory of the binary's
location. The whole pipeline is backend-agnostic except for the loader source itself.

#### Added
- `### Asset: name(...) -> body: string` heading kind, with `@content-type` (required) and `@path` (optional)
  directives parsed off the section body
- `lang.model.AssetContentType` closed registry for `text/html`, `text/css`, and `text/javascript` (with extension
  and per-type prompt resource); `BlockKind.Asset(contentType, outputPath)` discriminator on `BlockDef`
- `lang.model.AssetPaths` for the on-disk filename (`<sanitized>.<ext>`) and the relative-path resolution that
  honors `@path`
- `lang.compiler.AssetPrompts` and per-content-type system prompts under `core/.../resources/prompts/asset_*.md`
- `lang.compiler.AssetCompiler` for the backend-agnostic asset crystallization pipeline (LLM call, fence
  stripping, raw-content artifact at the asset's relative path)
- `lang.compiler.AssetWriter` placing crystallized asset content under the linker `outputDir` at link time
- `LanguageBackend.assetLoaderArtifact(blockDef)` abstraction; the Go backend implements it via
  `asset_loader.go.tmpl` to produce a function that reads the asset file relative to `os.Executable()` and exits
  fatally if the file is missing
- core `AssetPathsSuite` and Go-side `AssetLoaderSuite`; new parser and digest tests covering content-type
  validation, `@path` parsing, unsupported MIMEs, `..` rejection, missing `@content-type`, and digest invalidation
  on kind/content-type/path changes

#### Changed
- block CAS digest now includes the block kind and (for asset blocks) the content type and output path so changes
  to either invalidate the cache
- the Go linker now delegates asset content placement to `AssetWriter`, then writes the loader source for each
  asset block; non-asset block artifacts retain the existing emission path
- `examples/flight-control-system/ui.md` migrated from `@asset` directives to four `### Asset:` blocks
  (`renderIndexBody`, `renderDetailBody`, `renderStylesCss`, `renderAppJs`); `responseBody` in `api.md` now calls
  the asset loaders with zero arguments

#### Verification
```bash
sbt compile
# Passed

sbt test
# Passed: 245 total

sbt "run parse examples/flight-control-system/main.md"
# Passed: four asset blocks parsed with kind=Asset(<ContentType>,web), no diagnostics
```

## 2026-05-04

### Resource-backed Go runtime and templates

Go backend runtime helpers and source templates now live as bundled `.go` and `.tmpl` resources instead of large
embedded Scala strings. The source renderer loads those resources through a shared loader, while common asset
placeholder validation is shared with the core source template engine.

#### Added
- Go runtime resource files for env, filesystem, HTTP, log, process, random, terminal, and time builtins
- Go source template resources for generated flows, assets, structs, type files, and CLI entrypoints
- strict template placeholder validation for missing or unused Go template variables

#### Changed
- Go runtime emission now loads builtin-family implementations from resource files
- Go source rendering now reuses core asset placeholder validation for escaped and raw string placeholders
- parser diagnostics no longer special-case legacy `@template` directives

### Interactive console snake on the Go backend

The console snake example now targets the Go backend with raw key polling, timed frame updates, terminal restoration,
and explicit collision behavior for wall and body hits.

#### Added
- `examples/console-snake.md` with raw terminal input, timed updates, rendering, and movement/collision tests
- terminal raw-mode stdlib builtins: `terminalEnableRaw`, `readKey(timeoutMs)`, and `terminalRestore`
- Go runtime support for cbreak terminal input, nonblocking key reads, and terminal state restoration
- linker regression coverage for imported raw terminal helpers

#### Fixed
- console snake rendering skips out-of-bounds snake and food positions instead of indexing past the board
- terminal raw-mode output preserves normal newline behavior while reading single keys without echo

#### Verification
```bash
sbt "run parse examples/console-snake.md"
# Passed

sbt "testOnly LinkerBuiltinSuite"
# Passed: Total 25, Failed 0, Errors 0, Passed 25
```

## 2026-04-30

### One-way Go backend migration

Formosa now lowers flows, prompts, generated callables, stdlib artifacts, validation harnesses, runtime builtins, and
linked programs to Go. The old generated C backend, template/fragments resources, provider manifest machinery, and
platform provider sources have been removed rather than kept behind a compatibility layer.

#### Added
- `GoToolchain` wrapper for system `go build` and validation-harness execution
- Go prompt construction, type mapping, structured flow generation, source rendering, JSON derivation, and harness
  rendering
- Go standard-library runtime emission for env, fs, HTTP, log, process, random, terminal output, and time builtins
- bundled stdlib block artifacts as `.go` resources with ABI version 2

#### Changed
- block CAS snapshots now store `block.go` and Go toolchain metadata
- linker and test runner now emit multi-file Go modules and call `go build`
- Formosa scalar, struct, array, bytes, asset, and derived JSON code generation now targets native Go constructs
- runtime builtin declarations infer a Go runtime family from effects rather than selecting packaged providers
- terminal stdlib surface is reduced to portable standard-library output and line input helpers

#### Verification
```bash
sbt compile
# Passed

sbt Test/compile
# Passed

sbt "testOnly StructuredFlowGoGeneratorSuite"
# Passed: Total 11, Failed 0, Errors 0, Passed 11

sbt "testOnly ParserSuite GoGenerationPromptSuite StdlibBundleSuite StdlibBundlerSuite BlockStorageSuite ChatCompletionResponseParserSuite"
# Passed: Total 158, Failed 0, Errors 0, Passed 158

go version
# Blocked locally: go is not available on PATH
```

### Generic derives syntax and encode-only JSON derivation

Formosa now parses `@derives` directives as format-aware metadata while keeping JSON as the only implemented codec
backend. Structs can derive an encoder alone with `@derives json as <encoder>` or derive both encoder and decoder with
`@derives json as <encoder>, <decoder>`. Unsupported formats such as `yaml` parse far enough to report a clear semantic
diagnostic instead of being treated as invalid directive syntax.

#### Added
- generic `@derives <format> as <encoder>[, <decoder>]` parsing for struct-local derive directives
- encode-only JSON derivation that generates no `<Type>JsonResult` result struct
- derive format registry with JSON as the supported backend and clear diagnostics for unsupported formats

#### Changed
- generated derive callable definitions are now format-neutral encoder and decoder models
- JSON derive C rendering is routed through the registered JSON backend while preserving existing generated output
- import conflict checks now account for optional decoder names in derived callables

#### Fixed
- encode-only derives no longer reserve or conflict with the decoder result struct name
- generated name distinctness checks now apply only to supplied derive callable names

#### Verification
```bash
sbt "testOnly ParserSuite LinkerBuiltinSuite ImportResolverSuite"
# Passed: Total 185, Failed 0, Errors 0, Passed 185

sbt test
# Passed: Total 240, Failed 0, Errors 0, Passed 240
```

## 2026-04-29

### Struct-local JSON derivation and shared FmValue JSON runtime

Formosa now derives JSON encoder and decoder callables from struct metadata instead of exposing JSON serialization as a
compiler intrinsic. Struct declarations can opt in with `@derives json as <encoder>, <decoder>`, generated decoders
return typed result structs, templates reuse the same internal JSON runtime path, and the flight-control example now
ships typed seed data through an explicit derived encoder.

#### Added
- struct-local `@derives json as <encoder>, <decoder>` metadata for named structs
- generated JSON encoder and decoder callables plus synthetic `<Type>JsonResult` result structs for derived decoders
- internal `FmValue` JSON runtime support for generated stringify, parse, field lookup, type checks, arenas, and string
  escaping
- generated box/unbox adapters for scalars, strings, bytes, nested structs, and fixed-size arrays
- flight-control seed data structs and a deterministic `seedFlightsJson` flow that call the derived JSON encoder

#### Changed
- removed the public `toJson(value)` compiler intrinsic; unresolved `toJson(...)` calls now behave like ordinary missing
  callables unless the program defines one
- template `{{ json ... }}` insertion now boxes values and stringifies through the shared `FmValue` JSON runtime
- generated C typedefs for structs and fixed-size array wrappers are emitted in dependency order
- JSON derivation validation now checks generated encoder, decoder, and result-struct names against normal top-level
  declarations and other derived names

#### Fixed
- generated `types.h` no longer emits array wrapper typedefs such as `[Flight: 6]` before the referenced struct typedef
- malformed JSON, missing fields, wrong JSON types, and fixed-size array length mismatches now fail derived decoders with
  `ok = false` and an error string

#### Verification
```bash
sbt "testOnly ParserSuite LinkerBuiltinSuite"
# Passed: Total 165, Failed 0, Errors 0, Passed 165

sbt "testOnly StructuredFlowCGeneratorSuite LinkerBuiltinSuite"
# Passed: Total 36, Failed 0, Errors 0, Passed 36

sbt "run parse examples/flight-control-system/main.md"
# Passed

sbt test
# Passed: Total 235, Failed 0, Errors 0, Passed 235
```

## 2026-04-28

### Native flight-control example, expanded runtime helpers, and stdlib cache precedence

Formosa now includes a multi-file native HTTP flight-control example that serves vanilla HTML/CSS/JavaScript and JSON
API routes from one program. Runtime stdlib modules and POSIX providers have also been expanded for richer HTTP,
filesystem, terminal, process, random, and time use cases. Bundled stdlib artifacts now take precedence over local CAS
cache entries so old generated copies cannot shadow fixed standard-library implementations.

#### Added
- `examples/flight-control-system/` with shared configuration structs, API routing, persisted flight data, static UI
  generation, and a runtime HTTP `Main`
- decomposed JavaScript rendering blocks for constants, utilities, API client code, list-page behavior, detail-page
  behavior, and browser bootstrap wiring
- aggregate `std/runtime.md` plus expanded runtime helper coverage for HTTP request bodies/headers, filesystem
  operations, terminal output, process capture, random, and time providers
- a regression proving bundled `concatString` grows beyond the legacy fixed-size buffer behavior
- a follow-up implementation plan for generated C block prelude/include mitigation

#### Changed
- stdlib crystallization now checks bundled artifacts before local `.formosa` CAS cache entries
- the flight-control example centralizes route ids, HTTP methods, paths, JSON fields, statuses, DOM ids, response text,
  and status codes in configuration structs passed into blocks and flows
- `renderAppJs` is now deterministic flow wiring over smaller JavaScript-generation blocks
- the flight-control frontend now uses non-form editor panels and local DOM/state mutation for create, edit, delete, and
  status-transition actions after initial HTTP reads
- bundled stdlib artifact lookup now validates against the defining stdlib module, not unrelated application structs

#### Fixed
- stale local generated stdlib artifacts can no longer override corrected bundled stdlib implementations such as
  dynamic `concatString`
- stdlib blocks imported into struct-heavy programs no longer fall through to user crystallization because of unrelated
  application struct definitions
- the flight-control JavaScript extraction logic handles API envelopes whose `data` field contains a store object with
  a `flights` array instead of assuming `data` is directly iterable
- generated route parsing guidance avoids undeclared C library calls such as `strtol`

#### Verification
```bash
sbt "run parse examples/flight-control-system/main.md"
# Passed

sbt "run test examples/flight-control-system/main.md"
# Passed: no pure flow tests found

sbt "testOnly StdlibStringBlockSuite"
# Passed: Total 2, Failed 0, Errors 0, Passed 2

sbt "testOnly StdlibBundleSuite StdlibStringBlockSuite"
# Passed: Total 7, Failed 0, Errors 0, Passed 7
```

## 2026-04-27

### Bare call statements for discarded flow calls

Flows can now write side-effecting call statements directly as `someFlowOrBlock(...)` instead of spelling discarded
results as `_ = someFlowOrBlock(...)`. The parser still lowers these statements to discard nodes internally, preserving
ordered-flow semantics and call-site identity.

#### Added
- bare call statement syntax for top-level flow bodies, `do:` regions, loop bodies, and nested surface-flow blocks
- parser regression coverage for bare call statements and their ordered normalization

#### Changed
- example programs now use bare call statements for discarded effect calls instead of `_ = ...`

#### Verification
```bash
sbt compile
# Passed

sbt "run parse examples/runtime-random.md" "run parse examples/fs-binary-copy.md"
# Passed

sbt "run parse examples/fs-text-roundtrip.md" "run parse examples/http-hello.md" "run parse examples/http-dashboard.md" "run parse examples/http-todo.md" "run parse examples/cli-services.md" "run parse examples/console-snake.md"
# Passed

sbt "testOnly ParserSuite"
# Blocked by unrelated test-compile errors for missing lang.* re-exports such as lang.Port and lang.CallId
```

## 2026-04-24

### Removed legacy normalized-wire compatibility IR in favor of ordered flows only

Formosa no longer carries the pre-launch compatibility layer that lowered ordered flows into the older normalized wire
representation. Parsing and code generation now keep `OrderedFlow` as the single flow IR boundary, and parser
regression coverage has been rewritten to assert ordered-flow semantics directly instead of the removed compatibility
artifact.

#### Changed
- `src/main/scala/lang/FlowNormalizer.scala` — removed the ordered-flow to normalized-wire lowering path entirely
- `src/main/scala/lang/FormosaProgramModel.scala` — removed `NormalizedFlow`, `Endpoint`, `Wire`, and `ProgramDef.normalizedFlows`
- `src/main/scala/lang/parser/Parser.scala` and `src/main/scala/entrypoint/Main.scala` — stopped producing and logging the removed compatibility IR
- `src/main/scala/lang/source/SourceTemplateEngine.scala` and `src/main/scala/lang/compiler/Linker.scala` — removed dead normalized-flow backend helpers that were no longer on the production path
- `src/test/scala/ParserSuite.scala` — rewrote parser regressions to assert `OrderedFlow` structure and call identity directly

#### Fixed
- legacy compatibility-only code paths no longer mask the actual structured-flow pipeline used for parsing and code generation
- newer structured constructs such as `if`, `match`, and `loop` are no longer described or tested through a removed fallback IR

#### Verification
```bash
sbt compile
# Passed

sbt "testOnly ParserSuite"
# Blocked by unrelated test-compile errors in src/test/scala/entrypoint/MainSuite.scala
```

## 2026-04-24

### Unified diagnostic reporting across parse, import, compile, link, test, and CLI execution

Formosa now routes source-pipeline failures through a shared diagnostic model instead of relying on uncaught runtime
exceptions and ad hoc CLI logging. Parser, import resolution, normalization, compilation, linking, and flow-test
execution now return structured diagnostic reports with domain tags and best-available source locations, while
`Main.run` is the single reporting boundary that renders user-facing diagnostics and exits non-zero without emitting JVM
stack traces.

#### Added
- `src/main/scala/lang/Diagnostics.scala` with shared diagnostic domains, source references, report aggregation helpers, and CLI rendering
- parser/import source indexing so diagnostics can point to imported files, callable declarations, and test headings
- targeted regression coverage for aggregated parser failures, import-path diagnostics, flow-test aggregation, and CLI rendering without stack traces
- `src/test/scala/TestSupport.scala` to keep `Result[...]`-based test assertions concise

#### Changed
- `src/main/scala/lang/parser/Parser.scala` — now returns `Result[ProgramDef]`, aggregates stage-local semantic errors, and preserves best-available source refs through parsing and validation
- `src/main/scala/lang/ImportResolver.scala` — now returns `Result[ProgramDef]` and reports import cycles, missing files, and name conflicts as `importing` diagnostics
- `src/main/scala/lang/FlowNormalizer.scala`, `ProgramTrace.scala`, `src/main/scala/lang/compiler/{Compiler,LLMCompiler,Crystalliser,Linker,TestRunner}.scala` — now propagate structured diagnostic reports instead of failing through uncaught exceptions
- `src/main/scala/entrypoint/{CLI,Main}.scala` — command handlers now produce `Result[Unit]`, and `Main.run` now renders diagnostics consistently as the only CLI reporting boundary
- `src/main/scala/lang/FormosaProgramModel.scala` — `ProgramDef` now carries source metadata needed for downstream diagnostics
- parser/linker/test suites now assert on `Left(DiagnosticReport)` or rendered CLI output where failures are the expected behavior

#### Fixed
- malformed source files now fail with one rendered parsing diagnostic instead of a JVM stack trace
- import-resolution failures now include source locations from the importing file instead of surfacing as raw filesystem/runtime exceptions
- crystallization, linking, and flow-test failures now preserve stderr/stdout as structured diagnostic detail blocks
- legacy compatibility lowering no longer blocks successful parsing of newer structured flow constructs such as `if`, `match`, and `loop`

#### Verification
```bash
sbt test
# Passed: Total 203, Failed 0, Errors 0, Passed 203
```

## 2026-04-22

### Prompt interpolation in block descriptions and shared-id stabilization for `http-todo`

Blocks and effect blocks can now interpolate typed input references directly into their prompt descriptions using
`${...}` syntax. Interpolation is compile-time only and is rendered into the LLM prompt during crystallization, with
validation against block input types and in-scope structs. The `examples/http-todo.md` example now uses this feature to
thread a shared DOM-id structure through both HTML and JavaScript generation blocks so the generated ids stay aligned.

#### Added
- compile-time prompt interpolation syntax for block and effect-block descriptions using `${input}`, `${struct.field}`, `${array[0]}`, and nested combinations such as `${users[0].name}`
- escaped literal `${` support via `\${` inside descriptions
- `src/main/scala/lang/PromptInterpolation.scala` for interpolation validation and prompt rendering
- `src/test/scala/CGenerationPromptSuite.scala` and `src/test/scala/BlockDigestsSuite.scala` for interpolation-specific rendering and cache-digest coverage
- `TodoDomIds` plus `todoDomIds()` in `examples/http-todo.md` so shared DOM ids are defined once and passed into both rendering blocks

#### Changed
- `src/main/scala/lang/FormosaProgramModel.scala` — added prompt-template and interpolation path model types plus block-level prompt-template support
- `src/main/scala/lang/parser/BlockParser.scala` — now parses description interpolation syntax for blocks and effect blocks
- `src/main/scala/lang/parser/Parser.scala` — now validates interpolated paths against block inputs, structs, and fixed-size array bounds
- `src/main/scala/prompt/CGenerationPrompt.scala` — now renders interpolated descriptions into the user prompt sent to the model
- `src/main/scala/versioning/cas/BlockDigests.scala` — now hashes canonical prompt-template semantics instead of raw description text
- `src/test/scala/ParserSuite.scala` — added interpolation parsing and validation regression coverage
- `examples/http-todo.md` — changed `renderTodoShell` and `renderTodoAppEntry` to take `ids: TodoDomIds` and use `${ids...}` interpolation for HTML id attributes and JS DOM lookups

#### Fixed
- block prompts can now refer to typed input structure directly instead of repeating fragile prose-only naming conventions
- equivalent escaped and non-interpolated literal `${...}` text now stabilizes to the same canonical digest shape
- the `http-todo` example now has one explicit source of truth for task DOM ids across both generated blocks, reducing id drift in generated HTML/JS output

#### Verification
```bash
sbt "testOnly CGenerationPromptSuite BlockDigestsSuite"
# Passed: Total 5, Failed 0, Errors 0, Passed 5

sbt "run parse examples/http-todo.md"
# Passed
```

## 2026-04-22

### Simplified `match` / `case` expressions and statement-form branching

Flows now support a simplified Scala-style `match` / `case` construct for readable multi-branch selection. The new syntax works in both value-producing expression position and statement position, supports any number of literal cases, and lowers through the existing structured-flow pipeline into nested typed conditionals instead of introducing a separate backend.

#### Added
- source-level `scrutinee match` syntax with indented `case <literal>:` arms plus optional `default:`
- statement-form `match` support for unit-typed side-effecting branches
- parser and codegen coverage for string and numeric matches, case-type mismatches, unsupported scrutinee types, and statement-form unit enforcement

#### Changed
- `src/main/scala/lang/FormosaProgramModel.scala` — added source/ordered IR support for `match` branches and internal scalar equality atoms
- `src/main/scala/lang/parser/FlowParser.scala`, `Parser.scala` — added multiline `match` parsing, `case` / `default` arm parsing, statement-form lowering, and validation traversal for the new expression form
- `src/main/scala/lang/FlowNormalizer.scala` — lowers `match` into nested ordered structured conditions while evaluating the scrutinee only once
- `src/main/scala/lang/compiler/FlowSourceGenerator.scala` — added typed scalar match comparison rules, including `strcmp(...) == 0` for strings and match-only numeric literal widening for `int` -> `long` / `double`
- `src/main/scala/prompt/CGenerationPrompt.scala` and `src/main/scala/versioning/cas/BlockDigests.scala` — now render `match` expressions in prompt/debug/cache text paths
- `examples/http-todo.md` — replaced the long route/body/content-type `if ... then ... else` chains with `match`-based selection
- `src/test/scala/ParserSuite.scala`, `StructuredFlowCGeneratorSuite.scala` — added source-AST, ordered-IR, typing, and C-generation regression coverage for `match`

#### Fixed
- route and response selection code in `examples/http-todo.md` is now substantially more readable than the previous nested conditional chains
- statement-form `match` without an explicit `default` now lowers to a no-op unit fallback instead of requiring users to spell it out
- invalid match arms such as comparing a `string` scrutinee against an `int` case now fail with explicit typing errors during structured codegen

#### Verification
```bash
sbt "testOnly StructuredFlowCGeneratorSuite"
# Passed: Total 10, Failed 0, Errors 0, Passed 10

sbt "run parse examples/http-todo.md"
# Passed
```

## 2026-04-21

### Runtime stdlib modules, minimal HTTP provider sketch, and packaged provider resources

Formosa now exposes host-backed capabilities through importable stdlib runtime modules instead of requiring user
programs to inline builtin declarations. A minimal blocking `http/posix` provider sketch has been added together with
an `examples/http-hello.md` server example, and runtime provider manifests/C sources are now packaged under
`src/main/resources/runtime/providers/...` and materialized into the build directory at link time so provider-backed
programs no longer depend on repo-root runtime files.

#### Added
- `src/main/resources/stdlib/runtime/time.md`, `random.md`, `terminal.md`, and `http.md` as importable stdlib runtime modules that declare host-backed builtins
- `src/main/resources/runtime/providers/http/posix/` with a minimal blocking HTTP server provider implementation and manifest
- `examples/http-hello.md` as a minimal HTTP hello-world server using `@import std/runtime/http.md`
- import-resolution coverage in `src/test/scala/ImportResolverSuite.scala` proving stdlib runtime imports contribute builtins

#### Changed
- `examples/runtime-random.md` now imports `std/runtime/time.md` and `std/runtime/random.md` instead of declaring builtins inline
- `examples/console-snake.md` now imports `std/runtime/terminal.md`, `std/runtime/time.md`, and `std/runtime/random.md` instead of declaring builtins inline
- `src/main/scala/runtime/ProviderManifest.scala` now loads provider manifests and C sources from packaged classpath resources and can materialize selected provider sources into a build directory for compilation
- `src/main/scala/lang/compiler/Linker.scala` now extracts selected provider sources into the output directory before invoking `clang`
- `src/test/scala/ProviderManifestSuite.scala` now verifies packaged provider loading plus source materialization
- `README.md` now documents provider families as packaged runtime resources under `src/main/resources/runtime/providers/...`
- `build.sbt` and `src/main/resources/META-INF/native-image/resource-config.json` now include `runtime/providers/.*` in packaged resource inclusion

#### Fixed
- provider-backed builds no longer rely on checked-out repo-root `runtime/providers/...` paths at link time
- packaged runtime assets are now aligned with the stdlib packaging model, making jar/native-image distribution more self-contained
- the new HTTP provider surface is link-tested through `src/test/scala/LinkerBuiltinSuite.scala`

#### Verification
```bash
sbt "testOnly ProviderManifestSuite ImportResolverSuite LinkerBuiltinSuite"
# Passed: Total 23, Failed 0, Errors 0, Passed 23
```

## 2026-04-20

### Foundation standard-library layer

Formosa now ships a first-class `std/foundation.md` entrypoint as the canonical base standard-library import for essential pure helpers. The bundled stdlib has been reorganized into nested foundation modules, the shipped artifact manifest now records the defining module path for each bundled block, and the CLI once again exposes `bundle-stdlib` so the bundled artifact set can be refreshed intentionally.

#### Added
- `std/foundation.md` as the public base stdlib entrypoint
- nested foundation modules under `src/main/resources/stdlib/foundation/` for integer and string helpers
- bundled stdlib block artifacts for the new foundation helper set, including arithmetic, comparison, range, and string predicate helpers
- `formosa bundle-stdlib` CLI wiring to rebuild the bundled stdlib artifact set
- focused regression coverage in `src/test/scala/StdlibBundlerSuite.scala` and `src/test/scala/CLISuite.scala`

#### Changed
- `src/main/scala/lang/StdlibBundler.scala` — now records the relative owning stdlib module for each bundled block and bundles only the block definitions local to each module file
- `src/main/scala/lang/StdlibBundle.scala` — now resolves bundled block signatures through the recorded module path using the module's full struct context
- `src/main/resources/stdlib/bundled/manifest.json` — expanded from a single `math.md` block entry to the full foundation bundle manifest keyed by nested module paths
- `src/main/resources/META-INF/native-image/resource-config.json` — widened stdlib resource inclusion from specific files to the full `stdlib/.*` tree
- `src/main/scala/prompt/CGenerationPrompt.scala` — now remaps C-hostile callable names such as `abs` and `div` to reserved-safe generated C symbols
- `README.md` — documents `std/foundation.md` as the canonical base stdlib import
- `src/test/scala/StdlibBundleSuite.scala`, `ImportResolverSuite.scala`, `TestRunnerSuite.scala` — updated stdlib-facing coverage from `std/math.md` and `twiceInc` to foundation-based imports and helpers

#### Fixed
- bundled stdlib lookup now works correctly for nested foundation modules such as `foundation/string.md`
- shipped stdlib callables with conventional source names that collide with libc symbols, such as `abs` and `div`, now compile safely through generated C symbol remapping
- the documented `bundle-stdlib` workflow is now actually available from the CLI again

#### Verification
```bash
sbt "testOnly StdlibBundleSuite ImportResolverSuite TestRunnerSuite StdlibBundlerSuite CLISuite"
# Passed: Total 19, Failed 0, Errors 0, Passed 19
```

## 2026-04-13

### `#### Tests` for pure blocks and pure flows

Formosa now replaces legacy `#### Examples` with first-class `#### Tests` suites. Pure blocks can define named test cases with Flow-style setup statements plus top-level `expect ...` assertions, and those tests now drive block validation during crystallization. Pure flows can also define tests and run them explicitly through the new `test` CLI command, even when the flow is not reachable from `Main`.

#### Added
- `#### Tests` syntax with named `##### <single-line label>` cases
- Flow-style test bodies with setup statements and top-level assertions such as `expect expr`, `expect lhs == rhs`, and numeric ordering assertions
- block-local test harness generation for crystallization-time validation
- flow test execution through `formosa test <program.md>`
- flow test support for transitive pure-flow calls plus already crystallized pure block dependencies
- end-to-end flow test coverage in `src/test/scala/TestRunnerSuite.scala`

#### Changed
- `src/main/scala/lang/FormosaProgramModel.scala` — replaced block examples with first-class callable tests and added tests to source flows
- `src/main/scala/lang/parser/CallableParserSupport.scala`, `BlockParser.scala`, `BuiltinParser.scala`, `FlowParser.scala`, new `TestParser.scala` — removed `Examples` parsing, added `Tests` parsing, and threaded tests through both block and flow parsing
- `src/main/scala/lang/parser/Parser.scala` — added V1 test validation rules so effectful callables cannot define tests, block tests may only call the enclosing block, and flow tests are treated as pure-only
- `src/main/scala/lang/compiler/LLMCompiler.scala`, new `TestHarnessGenerator.scala` — replaced example-based block validation with generated test harnesses and updated retry/logging paths to report test failures
- `src/main/scala/lang/compiler/ClangCompiler.scala` — extended harness compilation to support multiple translation units for flow test execution
- `src/main/scala/lang/compiler/TestRunner.scala` — added explicit flow test execution, dependency traversal across pure flows, and fluid-block rejection for referenced block dependencies
- `src/main/scala/entrypoint/CLI.scala`, `Main.scala` — added the `test` command
- `src/main/scala/prompt/CGenerationPrompt.scala` — replaced prompt-side `Examples` rendering with `Tests`
- `src/main/scala/versioning/cas/BlockDigests.scala` — switched block cache invalidation from examples to normalized tests
- `README.md` — documented the `Tests` model and the new `test` CLI command
- `examples/*.md`, `src/main/resources/stdlib/math.md` — migrated shipped examples and bundled stdlib markdown from `Examples` to `Tests`
- `src/test/scala/ParserSuite.scala` — migrated parser coverage from examples to tests and added guardrail coverage for invalid test usage

#### Fixed
- flow tests now work for pure work-in-progress flows even when they are not reachable from `Main`
- flow tests now fail early with a clear error when a referenced pure block is still fluid and must be crystallized first
- bundled stdlib parsing and example-program parsing no longer depend on the removed `Examples` syntax

#### Verification
```bash
sbt test
# Passed: Total 140, Failed 0, Errors 0, Passed 140
```

### Boolean combinators in flow expressions

Flows now support boolean combinators `not`, `and`, and `or` directly in expressions, including grouped expressions with parentheses. The parser gives them standard precedence (`not` > `and` > `or`) and lowers them into the existing `if` expression form so short-circuit behavior flows through the current normalization and structured C generation pipeline without adding a separate backend path.

#### Added
- source-level boolean combinator syntax for flow expressions, including infix `and` / `or`, prefix `not`, and parenthesized grouping
- parser and codegen coverage for precedence, grouped `while` conditions, short-circuit lowering shape, and non-`bool` operand rejection

#### Changed
- `src/main/scala/lang/parser/FlowParser.scala` — added boolean-operator parsing with precedence and lowered `not` / `and` / `or` into nested `if` expressions; reserved those keywords inside flow expressions
- `src/test/scala/ParserSuite.scala` — added source-AST and ordered-IR tests for boolean combinators, including grouped conditions inside mutable-looking `while` sugar
- `src/test/scala/StructuredFlowCGeneratorSuite.scala` — added structured C generation coverage for nested boolean combinators and bool-only enforcement
- `README.md` — documented boolean combinator syntax, precedence, grouping, and keyword reservation in the flow expression guide
- `examples/logic.md` — replaced the old helper-block `and(...)` example with the new infix boolean syntax

#### Fixed
- flow conditions such as `while a and b:` and grouped forms like `while (a and b) or (not c):` now parse and compile through the normal flow pipeline
- boolean combinators now preserve short-circuit evaluation by lowering into existing structured conditional regions rather than eagerly evaluating both sides

#### Verification
```bash
sbt "testOnly ParserSuite StructuredFlowCGeneratorSuite"
# Passed: Total 115, Failed 0, Errors 0, Passed 115
```

## 2026-04-12

### Exact-only `@effects` declarations

Declared flow effects are now strict contracts. If a flow declares `@effects`, the inferred effect set must match exactly. The separate `@effects!` syntax has been removed from the language surface, parser, model, tests, examples, and docs.

#### Changed
- `src/main/scala/lang/Parser.scala` — removed the separate `@effects!` metadata path and now validates declared `@effects` as exact matches against inferred flow effects
- `src/main/scala/lang/FormosaProgramModel.scala` — removed the `exactEffects` flag from blocks, flows, and builtins so the model reflects a single exact-contract effect declaration model
- `src/test/scala/ParserSuite.scala` — updated parser coverage to assert exact-match behavior for declared effects and removed `@effects!`-specific expectations
- `README.md`, `CLAUDE.md` — updated the language guide and internal reference docs to describe `@effects` as exact and to remove `@effects!`
- `docs/expression-oriented-control-flow-effects-spec.md`, `docs/expression-oriented-control-flow-effects-implementation-plan.md` — aligned the design docs with exact-only declarations
- `examples/runtime-random.md`, `examples/console-snake.md` — replaced `@effects!` examples with `@effects`

#### Fixed
- flows no longer compile when they over-declare effect capabilities that are not actually used by the flow body
- stale effect annotations after refactors are now rejected by the compiler instead of being accepted as broader upper bounds

#### Verification
```bash
sbt "testOnly ParserSuite"
# Passed: Total 107, Failed 0, Errors 0, Passed 107
```

## 2026-04-08 (2)

### Harness artifact write fixes

#### Fixed
- `lang/compiler/LLMCompiler.scala` — `Files.createDirectories(dir)` is now called before writing `{blockName}_harness.c`, preventing a `NoSuchFileException` when the build directory does not exist yet at validation time (it was previously created only after `generate()` returned, in `Crystalliser`)
- `lang/compiler/LLMCompiler.scala` — `_harness.c` artifacts are no longer written for blocks with no examples; the resulting files were empty C harnesses with no test cases and no diagnostic value

## 2026-04-08

### Fixed-size arrays and snake-state cleanup

Formosa now supports fixed-size homogeneous arrays as first-class value types using `[type: size]` syntax. Arrays can appear in struct fields, block/builtin/flow ports, literals, and indexed expressions, and are lowered through the full parser → ordered IR → structured C → linker pipeline. The `console-snake` example can now model the snake body as one array field instead of sixteen separate positional fields.

#### Added
- fixed-size array type syntax such as `[int: 16]`
- array literals such as `[1, 2, 3]`
- zero-based indexing syntax such as `values[1]`
- parser/model/codegen/linker tests covering array types, literals, indexing, and end-to-end execution

#### Changed
- `lang/FormosaProgramModel.scala` — introduced `FormosaType` plus array-aware AST/IR nodes for array literals and indexing
- `lang/Parser.scala` — added recursive type parsing for arrays, array literal parsing, and postfix indexing parsing
- `lang/FlowNormalizer.scala` — normalized array literals and indexing into the ordered IR and compatibility endpoints
- `lang/FormosaTypeMapping.scala` — generalized type mapping, JSON example rendering, CLI type handling, and C type naming for array wrapper types
- `lang/source/SourceTemplateEngine.scala` — emits array wrapper typedefs, array-aware signatures, and composite output rendering
- `lang/compiler/StructuredFlowCGenerator.scala` — added array type inference, array literal emission, indexing emission, and local array typedef header generation
- `lang/compiler/Linker.scala` — made composite-type handling array-aware and ensured generated programs include array typedef headers when needed
- `lang/compiler/LLMCompiler.scala`, `prompt/CGenerationPrompt.scala` — threaded array typedefs through block prompting and validation harness generation
- `README.md` — documented fixed-size array syntax and examples
- `examples/console-snake.md` — replaced `p0` through `p15` with `segments: [int: 16]` and updated the game-state/rendering specs to describe indexed array semantics

#### Fixed
- edits to bullet-list specification text inside effect/block descriptions now affect the parsed `BlockDef` and therefore invalidate the crystallization cache correctly
- effect specs like `renderGame` in `examples/console-snake.md` no longer appear “definition unchanged” when only non-example bullet prose changed

#### Verification
```bash
sbt test
# Passed: Total 128, Failed 0, Errors 0, Passed 128

sbt "testOnly ParserSuite"
# Passed: Total 106, Failed 0, Errors 0, Passed 106
```

## 2026-04-07

### Expression-oriented flows, effect capabilities, builtins, and runtime providers

Formosa's flow model has been upgraded from a one-shot DAG/wire pipeline into an expression-oriented structured-flow language. Flows now preserve call-site identity, deterministic source order, structured branching, loops, loop-carried state, effect capability tracking, runtime-backed builtins, provider-selected C runtime sources, and mutable-looking syntax sugar that lowers back into the loop core.

The compatibility wire IR still exists for inspection and older simple-flow tests, but the production linker now emits structured C from the ordered flow IR.

#### Syntax

Value-producing `if`:

```markdown
### Flow: Main(flag: bool) -> result: int
result = if flag then 1 else 0
```

Ordered `do` regions:

```markdown
### Flow: Main() -> result: int
result =
  do:
    x = add(20, 22)
    yield x
```

Loop-carried state:

```markdown
### Flow: sumTo(n: int) -> result: int
result =
  loop (i = 0, acc = 0):
    if lt(i, n) then
      recur(add(i, 1), add(acc, i))
    else
      yield acc
```

Mutable-looking sugar over the same loop core:

```markdown
### Flow: Main(n: int) -> result: int
var i = 0
var acc = 0
while lt(i, n):
  acc := add(acc, i)
  i := add(i, 1)
result = acc
```

Effect declarations and exact effect checking:

```markdown
### Effect: printLine(msg: string)
@effects console.write
Prints msg.

### Flow: Main(msg: string) -> unit
@effects console.write
_ = printLine(msg)
```

Runtime-backed builtins:

```markdown
### Builtin: randomInt() -> result: int
@effects random
@provider random
Returns a pseudo-random integer.
```

#### Key rules
- Flows are now parsed into a source AST and lowered into an ordered ANF-style IR before codegen
- Every call expression carries a stable `CallId`, so repeated calls to the same callee are distinct
- Evaluation order is explicit and deterministic in the ordered IR
- `if` is value-producing; branches are represented as ordered regions
- `do` is an ordered scoped region that yields a value
- `loop` uses explicit loop-carried bindings; loop bodies terminate through `yield` or `recur`
- `var`, `:=`, and `while` are surface sugar only; they lower to loop-carried state and do not introduce hidden global mutation
- Effect blocks must declare `@effects`
- Flows infer effects from their bodies; declared `@effects` must match exactly
- Builtins must declare both `@effects` and `@provider`
- Provider implementations are selected from `.formosa/config.yaml` and linked as checked-in C runtime sources
- Pure value-returning `Main` flows still print their final result; `unit` effect-driven `Main` flows run without synthetic output

#### Added
- `README.md` — practical language guide covering blocks, effect blocks, builtins, `if`, `do`, `loop`, mutable-looking sugar, effect declarations, providers, and `Main` runtime semantics
- `docs/expression-oriented-control-flow-effects-spec.md` — design spec for the structured-flow/effects/runtime-provider model
- `docs/expression-oriented-control-flow-effects-implementation-plan.md` — implementation plan with phases, acceptance criteria, and completed implementation notes
- `BOARD.md` — tracking board for the structured-flow/effects/provider initiative
- `examples/mutable-sum.md` — example showing `var`, `:=`, and `while` lowering into loop-carried state
- `examples/runtime-random.md` — example showing runtime-backed builtins with exact `@effects` checking
- `runtime/providers/time/posix/provider.yaml`, `runtime/providers/time/posix/time_posix.c` — POSIX time provider with `sleepMs` and `nowMs`
- `runtime/providers/random/libc/provider.yaml`, `runtime/providers/random/libc/random_libc.c` — libc random provider with `randomInt`
- `runtime/providers/terminal/posix/provider.yaml`, `runtime/providers/terminal/posix/terminal_posix.c` — POSIX terminal provider with raw mode helpers and `readKey`
- `runtime/ProviderManifest.scala` — provider manifest loader for runtime provider metadata
- `lang/compiler/StructuredFlowCGenerator.scala` — structured C generator for ordered flows, including `if`, `loop`, `yield`, `recur`, scoped regions, and unit-valued structured expressions
- `test/StructuredFlowCGeneratorSuite.scala` — codegen tests for structured `if` and `loop`
- `test/ProviderManifestSuite.scala` — provider manifest loading tests
- `test/LinkerBuiltinSuite.scala` — linker/runtime tests for builtins, provider failures, unit `Main`, structured loops, mutable sugar, and terminal-backed flows

#### Changed
- `lang/FormosaProgramModel.scala` — introduced the structured source-flow model (`FlowExpr`, `FlowStmt`, `FlowRegion`, `LoopBinding`, `LoopBody`), ordered IR (`OrderedFlow`, `OrderedStmt`, `OrderedValue`, `OrderedAtom`, `OrderedRegion`), effect sets, builtin definitions, declared/inferred effects, and retained `NormalizedFlow` as compatibility/debug IR
- `lang/Parser.scala` — replaced direct wire lowering with a staged pipeline: parse source flow → lower to structured flow AST → normalize to ordered IR → optionally lower simple subsets to compatibility `NormalizedFlow`; added literals, nested calls, field access, struct literals, `unit`, `do`, `if`, `loop`, `yield`, `recur`, `var`, `:=`, `while`, `@effects`, `@provider`, and `### Builtin:` parsing; added effect inference and validation
- `lang/FlowNormalizer.scala` — added ANF-style ordered normalization for expression flows, deterministic temp binding, branch regions, loop-carried values, and compatibility lowering only for the older simple subset
- `lang/compiler/Linker.scala` — switched the production link path from `NormalizedFlow` to `OrderedFlow`; added builtin resolution, provider manifest loading, provider source inclusion, and structured main/sub-flow C generation
- `lang/ir/IRTemplateEngine.scala` — added ordered-flow overloads, builtin extern declarations, and support functions needed by structured codegen
- `config/FormosaConfig.scala` — added runtime/config loading for crystallization and CLI execution
- `Core.scala`, `Main.scala` — wired the CLI/runtime configuration into the linker; `parse` output now reports builtins and surfaces structured-flow/effect information
- `lang/ImportResolver.scala` — extended raw-program merging/conflict detection to include builtins
- `README.md` — embedded and streamlined the language guide for structured flows, effects, builtins/providers, example programs, and links to the deeper design spec/plan/board
- `test/ParserSuite.scala` — expanded coverage to 100+ parser/model tests, including structured control flow, mutable sugar, exact effects, builtin parsing, provider-backed examples, and compatibility-IR retention

#### Fixed
- Repeated calls to the same callee in a flow no longer collide; call identity is now represented by call-site ids instead of callee name alone
- Independent effect calls now preserve source order through the ordered IR instead of depending on DAG topological sorting
- Unit-valued structured expressions no longer emit invalid `void` temporaries during C generation
- Terminal raw-mode provider guards `tcgetattr` / `tcsetattr` failures so non-interactive test execution does not leave invalid terminal state

#### Verification
```bash
sbt test
# Passed: Total 123, Failed 0, Errors 0, Passed 123
```

## 2026-04-06

### `@import` directive — multi-file Formosa programs

A file can now pull in blocks, flows, and structs from other files using `@import <relative-path>` directives placed at the top of the file (before any `##`/`###` definitions). The runtime resolves all transitive imports into a single flat `ProgramDef` before compilation, so the rest of the pipeline is unchanged.

#### Syntax

```markdown
@import lib/math.md
@import types.md

### Flow: Main(n: int) -> result: int
result = triple(n)
```

Key rules:
- Import paths are relative to the importing file's directory
- Transitive imports are supported (A → B → C; C's definitions are visible in A)
- Diamond imports are handled correctly (a shared dependency is included exactly once)
- Circular imports are detected and produce an error at load time
- Name conflicts (duplicate block, flow, or struct names across files) produce an error
- The `Main` flow of any imported file is silently excluded, so a library file can be used both stand-alone and as an import without modification

#### Added
- `lang/ImportResolver.scala` — new `ImportResolver.load(path)` entry point; depth-first resolution with cycle detection, diamond-deduplication, name-conflict checking, and `Main`-flow exclusion for imported files; `MergeState` accumulates a `RawProgramDef` across files
- `test/ImportResolverSuite.scala` — 10 fixture-based tests covering: single file, imported block visible in flow, imported struct as port type, transitive imports, diamond deduplication, `Main` exclusion, circular import error, cross-file name conflict, local-vs-import conflict, subdirectory path resolution, and missing-file error

#### Changed
- `lang/Parser.scala` — `parseProgramDef` split into `parseRaw` (parse only, returns `RawProgramDef` + import paths) and `buildProgramDef` (validate + desugar); both made `private[lang]` for use by `ImportResolver`; added `extractImportPaths` public helper; `RawFlow` and new `RawProgramDef` promoted to `private[lang]` visibility
- `Main.scala` — `parseProgramDef` now delegates to `ImportResolver.load` instead of calling `Parser.parseProgramDef` directly, enabling import resolution on all CLI modes
- `test/ParserSuite.scala` — 6 new tests for `extractImportPaths` (single import, multiple imports, blank lines, no imports, stops at first non-import line, skips `@import` lines when parsing blocks)

## 2026-04-04 (2)

### Effect blocks — side effects via `### Effect:` syntax

Formosa can now express side-effectful operations (console I/O, file writes, database calls, etc.). A new `### Effect:` block variant compiles to a `void` C function with no return value and no example validation requirement. Flows may produce no return value by declaring `-> unit` as their output type.

#### Syntax

```markdown
### Effect: printLine(msg: string)
Prints msg to stdout followed by a newline.

### Flow: Main(msg: string) -> unit
- _ = printLine(msg)
```

Key rules:
- `### Effect: name(params)` — no `->` output spec and no examples required
- Effect blocks are called in flows with any result variable (`_ = effect(args)` by convention); the result is never usable as input to downstream blocks
- `unit` is a valid output type for flows and blocks; `unit` as an input type is a parse error
- Zero-input effect blocks are fully supported

#### Added
- `lang/Parser.scala` — `effectHeading` parser (`### Effect: name(params)`, no return spec); `effect` parser rule produces `BlockDef` with `output = Port("_", "unit")`; `topLevel` updated to include `effect` before `block`; added `"unit"` to `scalarTypes`
- `prompt/CGenerationPrompt.scala` — `renderSystemForEffect`: system prompt variant that permits I/O (`printf`, `fprintf`, file ops, etc.)
- `examples/print-greeting.md` — new example demonstrating effect block + unit flow

#### Changed
- `lang/FormosaTypeMapping.scala` — added `"unit" -> "void"` to the type mapping, `case "unit" => ""` to `getFormat`, and explicit error for `unit` in `parseArgument`
- `prompt/FormosaPrompt.scala` — `cType` maps `"unit"` → `"void"`
- `lang/Parser.scala` — `desugar` skips `varToEndpoint` registration for unit-returning callees (their result is discarded); adds a sentinel wire for zero-input effect callees so they appear in `getCalleeNames` and the topological sort; skips the `OUT` wire for unit-typed flows; rejects `unit` as an input type on blocks and flows
- `lang/ir/IRTemplateEngine.scala` — `renderCallAssignment` emits a bare `cName(args);` call (no assignment) when `retType == "void"`; `renderFlow` takes `returnSrc: Option[String]` and omits the `return` statement for void flows; `renderOutputStatement` returns `""` for `unit`-typed output ports
- `lang/compiler/Linker.scala` — `generateFlowC` guards `returnSrc` computation for void flows and passes `Option[String]` to `renderFlow`; `generateMainC` guards `outSrc` computation for unit flows
- `lang/compiler/LLMCompiler.scala` — `generate` selects `renderSystemForEffect` when `block.output.tpe == "unit"`; `blockPreamble` prepends `#include <stdio.h>` for effect blocks
- `prompt/CGenerationPrompt.scala` — `renderUser` branches on `block.output.tpe == "unit"`: effect blocks receive a spec without an examples section and with explicit "side effect expected" wording
- `test/ParserSuite.scala` — 12 new tests covering effect block parsing, unit flow wiring, sentinel wire, type validation, and coexistence with regular blocks

## 2026-04-04

### Centralized C code rendering in IRTemplateEngine

All C string templates that were scattered across `LLMCompiler` and `Linker` have been extracted into `IRTemplateEngine` as named render functions. Previously, raw multiline C string literals were embedded directly in compiler and linker logic; they now live alongside the existing `renderMain`, `renderFlow`, and `externDecls` functions.

#### Changed
- `lang/ir/IRTemplateEngine.scala` — added six new render functions: `renderBlockPreamble` (stdint.h + optional string.h + struct typedefs header), `renderStructTestCase` (C test block for struct return types), `renderScalarTestCase` (C test block for scalar return types), `renderValidationHarness` (full harness `.c` file), `renderCallAssignment` (wire variable declaration and call), `renderOutputStatement` (printf for the main flow's output port, struct or scalar)
- `lang/compiler/LLMCompiler.scala` — `buildValidationHarness` and `blockPreamble` now delegate all C string construction to `IRTemplateEngine`; also fixed stale `CGenerationPrompt.renderStructTypedefs` calls (method does not exist there) to use `IRTemplateEngine.renderStructTypedefs`
- `lang/compiler/Linker.scala` — `generateMainC` and `callSection` now delegate output printf and call-assignment rendering to `IRTemplateEngine`

## 2026-04-03 (4)

### Block crystallization cache

Re-running `crystallize` on an unchanged program no longer re-invokes the LLM. Before crystallizing each block, the runtime computes a SHA-256 digest of the normalized block definition (name, ports, description, examples) and compares it against the digest stored in `lock.json` from the previous run. On a match, the previously generated C source is loaded directly from the CAS and the LLM + clang pipeline is skipped entirely.

#### Changed
- `versioning/cas/CasRepository.scala` — `lock.json` entries upgraded from a bare ref string to `{"ref": "sha256:…", "defHash": "…"}`; `pin()` now stores both; new `pinnedEntry(blockId)` returns `(ref, defHash)`; new `defDigest(blockDef)` hashes only the normalized definition (no C source); backward-compatible with old string-format lock entries (defHash treated as empty, triggering one-time re-crystallization)
- `versioning/cas/BlockStorage.scala` — new `tryLoad(blockDef)` checks the pinned defHash against the current definition; on a hit, loads C from CAS and returns a `Block` directly without touching the LLM
- `Main.scala` — `crystallize` attempts `blockStorage.tryLoad` before calling `Crystalliser.crystallise`; logs `'name' definition unchanged — using cached version` on a cache hit

## 2026-04-03 (3)

### Simplified type system; flow descriptions; bullet-style assignments

#### Type system cleanup
Removed all WASM-era type names (`i32`, `i64`, `f32`, `f64`, `str`) from the language. The type system is now a direct Formosa→C mapping with no aliases:

| Formosa | C |
|---------|---|
| `int` | `int32_t` |
| `long` | `int64_t` |
| `float` | `float` |
| `double` | `double` |
| `string` | `const char*` |

#### Changed
- `lang/Parser.scala` — removed `typeAliasMapping` and `normalizeType`; `typeName` is now a direct `ident` parse with no post-processing
- `lang/FormosaTypeMapping.scala` — replaced `"str"` with `"string"` in `mapping`, `getFormat`, and `parseArgument`
- `lang/compiler/LLMCompiler.scala` — `isString` check and `needsString` check use `"string"` only
- `prompt/FormosaPrompt.scala` — `cType` matches `"string"` only (no `"str"` branch)
- `CLAUDE.md` — type table updated to remove alias column and WASM names
- `test/ParserSuite.scala` — removed alias normalisation tests; updated all `Port` assertions to use canonical type names; legacy WASM-type test removed
- `examples/calculator.md`, `examples/reverse-string.md` — `str` → `string`

#### Flow descriptions
Flow bodies may now include free-prose description lines between the heading and the wire assignments. Previously any such lines caused the assignments to be silently dropped.

#### Added
- `lang/Parser.scala` — `flowDescLine` parser skips non-heading, non-assignment lines inside a flow body

#### Bullet-style assignments
Wire assignments inside flow bodies may optionally be prefixed with `- ` (e.g. `- result = evalExpr(expr)`), matching the bullet style already used for block examples.

#### Changed
- `lang/Parser.scala` — `assignmentLine` accepts an optional leading `- `; `flowDescLine` negative lookahead extended to also exclude `- ident =` lines

#### Added
- `examples/calculator.md` — expression evaluator supporting `+`, `-`, `*`, `/`, parentheses, and unary minus via a recursive-descent parser block

## 2026-04-03 (2)

### Flows as first-class callables; single output constraint

Non-Main flows can now be called from other flows using the same `result = flowName(args)` syntax as blocks. Each flow produces exactly one output value, enabling direct chaining: a sub-flow's output can be passed as an argument to the next callee. The `Main` flow is the program entry point and cannot be called by other flows.

The linker generates a plain C function per non-Main flow and links everything into one binary. Flows may only reference blocks or flows defined earlier in the file — forward references and self-recursion are prevented by construction.

#### Changed
- `lang/FormosaProgramModel.scala` — `Flow.outputs: List[Port]` → `output: Port`; `getBlockNames` renamed to `getCalleeNames`
- `lang/Parser.scala` — `desugar` resolves callee names against both `blockDefs` and `flowDefs`; calling `Main` from another flow is a parse-time error; `parseProgramDef` builds `flowDefs` incrementally via `foldLeft` so each flow can only reference previously defined flows
- `lang/compiler/CLinker.scala` — `link()` accepts `allFlows: Map[String, Flow]`; new `generateFlowC` emits a C function per non-Main flow; `externDecls` and `callSection` handle block and flow callees uniformly; `topologicalOrder` uses `getCalleeNames`
- `Main.scala` — single `link()` call targeting the Main flow; non-Main flows passed as `allFlows`
- `test/ParserSuite.scala` — updated `flow.outputs` reference; added tests for sub-flow call desugaring, rejection of `Main` calls, and undefined flow references

#### Added
- `examples/calorie-goal.md` — fitness calculator showcasing sub-flow composition: `BMR` and `TDEE` sub-flows chain together inside `Main`

## 2026-04-03

### Added string type

Blocks and flows can now declare ports with type `string` (alias `str`), mapped to `const char*` in generated C. String functions (`strlen`, `strcpy`, `strcmp`, etc.) are available in LLM-generated blocks. String literals in examples use JSON string syntax: `greet(name="world") == "hello"`.

Validation harnesses use `strcmp` instead of `!=` for string output comparison. `<string.h>` is prepended to block source automatically when any port is a string type, so LLM-generated code can call string functions without emitting `#include` directives.

#### Added
- `lang/compiler/LLMCompiler.scala` — `cType`, `formatSpec` handle `string`; `jsonToCLiteral` handles `ujson.Str`; `escapeC` helper for C string literal escaping; `buildValidationHarness` uses `strcmp` for string comparison and conditionally adds `<string.h>`; `blockPreamble` prepends standard headers to every compiled block source
- `lang/compiler/CLinker.scala` — `cType`, `printfFmt`, `argvParser` handle `string` (`argv[idx]` passthrough, no conversion needed)

#### Changed
- `lang/Parser.scala` — `typeAliasMapping` gains `"str" -> "string"`
- `prompt/FormosaPrompt.scala` — `cType` maps `"string" | "str"` → `"const char*"`
- `prompt/CGenerationPrompt.scala` — system prompt updated to mention `const char*`, `string.h`, and the no-heap-allocate constraint for string returns
- `test/ParserSuite.scala` — added tests for `str`→`string` normalization, `string` passthrough, and string example value parsing

#### Fixed
- Unescaped quotes in validation harness FAIL messages: string literals like `"Hello"` are now escaped to `\"Hello\"` inside the printf format string
- `[llm]` log lines demoted from `info` to `debug` level

## 2026-04-02 (3)

### Replaced wire-list flow syntax with assignment-style body

Flow bodies are now written as a sequence of assignment lines (`result = block(arg1, arg2, ...)`) instead of explicit wire bullets (`- IN.x -> block.port`). Positional arguments map to block input ports in declaration order; the output variable must match the flow's declared output name.

#### Before
```
### Flow: Main(voltage: double, current: double, hours: double, pricePerKwh: double) -> (totalCost: double)
- IN.voltage -> power.voltage
- IN.current -> power.current
- power.watts -> energy.powerWatts
- IN.hours -> energy.hours
- energy.kwh -> cost.energyKwh
- IN.pricePerKwh -> cost.pricePerKwh
- cost.total -> OUT.totalCost
```

#### After
```
### Flow: Main(voltage: double, current: double, hours: double, pricePerKwh: double) -> totalCost: double
watts     = power(voltage, current)
kwh       = energy(watts, hours)
totalCost = cost(kwh, pricePerKwh)
```

#### Changed
- `lang/Parser.scala` — replaced `wireLine` + `parseWireLine` + `endpointFromString` with `assignmentLine` / `argList` parsers; added `FlowAssignment` and `RawFlow` intermediate types; added `desugar` which resolves positional args to named ports using block definitions and emits `Wire` objects; `flowHeading` now uses `outputSpec` (same as block headings) so the output is `-> name: type` rather than `-> (name: type)`; `parseProgramDef` performs desugaring after separating blocks from raw flows
- `examples/flow.md` — updated to new syntax
- `examples/electricity.md` — updated to new syntax
- `test/ParserSuite.scala` — replaced wire-parsing tests with assignment desugaring tests; added `"desugars positional args to named-port wires"` and `"desugars multi-step flow with intermediate variables"`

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
