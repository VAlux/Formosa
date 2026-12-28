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
- inspect reachable guarantees, implementation evidence and unresolved assumptions offline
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

Use `.fz` for programs and imports. Declarations start in column one with `const`, `enum`, `struct`, `block`, `effect`,
`builtin`, `flow`, `asset` or `static asset`. Indent bodies by two spaces per level. Metadata precedes
the body. Named `test <name>` cases follow the body at the same indentation with assertions one level
deeper. Standalone `//` comments are allowed outside prompts and literal assets. See [README.md](README.md).

Struct literals (including JSON-style keys) and array literals can span lines in flows and tests,
including call arguments and `expect` comparisons. Indent contents two spaces beyond the opening
line and align the closing delimiter with that line. Keep commas between entries.

Strings support `\"`, `\\`, `\n`, `\r`, `\t` and `\uXXXX`. Any other escape is an error. An integer literal is an `int`
when it fits, and becomes a `long` where a `long` is expected. A decimal literal is a `double`, and becomes a `float` where a `float` is
expected.

## Editor support

[Zed and Neovim](editors/README.md) share the ABI 14 Tree-sitter grammar under
`editors/tree-sitter-formosa`. Both detect `.fz` files and highlight them offline. The Scala parser
remains authoritative. When syntax changes, update the grammar, scanner as needed, corpus and
highlight tests, and canonical query together. Regenerate and commit the C sources, synchronize
both editor queries with `editors/sync-queries.sh`, and pin the grammar commit in the Zed manifest.
The editor workflow is independent of SBT and requires no model provider.

## Language Capabilities That Matter Most
The source language currently supports these major concepts:

- `const` declarations for number, string and Boolean literals, usable in flows, contracts and tests
- closed `enum` types with named variants, exhaustive matching and finite membership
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
- fixed-size homogeneous arrays, and lists of any length
- typed scalars like `int`, `long`, `float`, `double`, `string`, `bool`, and `unit`
- imports via top-level `@import`, including bundled `std/...` modules
- file-backed `@asset` prelude directives for serving real HTML, CSS, and JavaScript from Formosa; parameterized
  assets support placeholder interpolation
- struct-local `@derives <format> as <encoder>[, <decoder>]` directives for deterministic codec callables; `json`
  is currently the supported format
- flow expressions including nested calls, field access, indexing, `if`, `do`, `loop`, arithmetic, comparison and boolean operators, and scalar-literal `match`
- callable tests using flow-style setup, including `var` and `:=`, plus top-level `expect ...` assertions that read the
  current values
- array and list indexes checked at run time: a program or flow test stops with the source line, and the terminal is restored after
  any runtime failure. Exported Go libraries use Go's own check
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

## Types

`lang.types.TypeChecker` gives every expression in every flow and test a type, or reports an error at its line. This includes
flows that `Main` doesn't reach. Later stages never infer. `FlowNormalizer` copies the types into the ordered form, and an error
raised in Go generation is a mistake in the compiler. Two types are the same only if they are written the same, and values never
convert implicitly.

Each expression is either **inferred** from its parts or **checked** against a type that is already known from an input, output,
field, argument or written type. One mistake gives one message.

| Expression | Rule |
| --- | --- |
| Whole number | `int` if it fits, otherwise `long`. Also accepted as `long`, `float` or `double` |
| Decimal number | `double`. Also accepted as `float` |
| Call | The number of arguments matches the signature, and each argument is checked against its input |
| `{x: 1}` | Checked against a known struct type. Otherwise exactly one struct must have these fields and accept the values |
| `{s with f: v}` | The type of `s`. Each field exists and appears once |
| `[a, b]` | Items share one type. A list where one is expected, otherwise a fixed array. `[]` needs a known type |
| `x[i]` | `i` is an `int` |
| `if`, `match` | Branches share one type. The condition is `bool`, and each `case` is a literal of the matched type |
| `loop` | The type of its `yield`, which must exist. Each `recur` argument is checked against its binding. A start value can use the bindings before it |
| `map`, `filter`, `fold` | `filter` needs `bool`. The function in `fold` gives the type of the first value |

Expressions that must share a type, such as operands, branches and items, take it from the first one that isn't only number
literals or `[...]`. The others are checked against it. If all are number literals, the widest type wins.

| Statement | Rule |
| --- | --- |
| `x = e` | `x` gets the type of `e`, which can't be `unit`. Binding the name again starts a new value |
| `x: T = e`, `var x: T = e` | `e` is checked against `T`. Works in flows, tests, `do:` and `loop` bindings |
| `var x = e`, `x := e` | Updates are checked against the first value. A literal in a `var` that is the output takes the output type |
| Output | Every flow with an output assigns it |
| `expect a == b` | Operand rules apply. Tests also compare structs, arrays, lists and `bytes` |

Flows can call flows, and structs can use structs, that are declared later. Cycles are errors, except for direct recursion with
`@decreases`. Effects are inferred in call order.

`NodeInfo` holds the position and type of a source node outside equality and `productIterator`, so neither can change a
fingerprint or block digest. A pass that rebuilds a node must pass on `node.info`. Block tests keep number literals as written,
because the digest includes them. `CheckerGoldenSuite` records the digests of all examples and library files, and
`RandomProgramSuite` compiles random programs that follow these rules.

## Constants

`const Limit = 28000` names one number, string, `true` or `false` literal. Expressions, types and enum variants aren't
accepted as values. Constants share the namespace of other declarations and are imported with them. Inputs, outputs and local
bindings hide a constant with the same name.

`ConstantInliner` replaces uses with the literal before `TypeChecker` runs, so the type follows each context exactly as a
literal does. `ContractTypeChecker` does the same in contracts, which accept only whole numbers and Booleans. Later stages,
block digests and proofs therefore see values, and replacing a literal with an equal constant invalidates nothing. Block
contracts are checked in `ProgramBuilder`, after imports are merged. Verification messages keep the constant's name, while
`implement` and verified generation show its value. Impact analysis lists a changed constant next to the declarations whose
meaning changed. Constants can't be used in `case` patterns, array sizes, contract indexes or prompt interpolation.

## Finite policies

Declare an `enum` with one distinct, payload-free identifier per indented line. The type is nominal.
Use `FlightStatus.Delayed` in expressions and tests. Pattern names and the members of
`status in {Delayed, Departed}` resolve against the operand type. Membership takes a nonempty list
of distinct variants, evaluates its operand once and binds more tightly than `not`, `and` and `or`.
Every enum match lists each variant exactly once, without `default`. Scalar match rules are unchanged.

Flow operators bind in the order unary `-`, `* / %`, `+ -`, one comparison, `not`, `and`, `or`. Operands share one type.
A number literal takes the type of the other side or its destination. Integers wrap, and
dividing or taking a remainder by zero gives zero for every numeric type. `+` also joins strings. `%` needs integers, ordering needs numbers, and
equality also accepts `bool`, `string` and enums. `FlowNormalizer` folds constant arithmetic with the same rules. The
verifier maps operators to contract terms and reports `/`, `%` and strings as unsupported.

`f"{won} won"` is an interpolated string in flows and flow or block tests. Braces hold any inline expression of type `int`,
`long`, `float`, `double`, `bool` or `string`, including calls and nested strings. `{{` and `}}` are literal braces, and other
escapes match plain strings. Decimals print without an exponent, with the fewest digits that read back as the same value, so
`2.0` gives `2`. There are no width or precision options. The parser produces `FlowExpr.Format`, `TypeChecker` checks and
records the part types, and `FlowNormalizer` lowers it to `+` with `OrderedAtom.Text` around numbers and Booleans. Scanners that
run before the expression grammar must use `ParserKit.maskStrings`, because braces can contain quotes. Plain strings and block
descriptions keep their own rules: `{` is text in a string, and `${name}` is a prompt reference in a description.

`{value with field: x}` copies a struct and replaces the named fields. The value before `with` is evaluated once and doesn't
change. `TypeChecker` checks field names and types and records the struct. `FlowNormalizer` lowers the update to a full
struct value. Block tests can use updates too.

`if condition:` with optional `else if` and `else:` is a statement, and so are `while` and `for`. Flow lowering turns them into
`Branch`, `Repeat` and `For` statements that list the outer `var` names they update, so nested updates reach the code after the block. Plain
bindings end with their block. Variables keep the type of their first value, except that a literal takes the output type when
the variable is the output. Branches can be verified. `while` and `for` can't, so use an annotated `loop` for proofs. `do:` and
`loop` bodies accept statement `if` and `for` without variable updates. Expressions continue across lines inside any brackets.

`for x in low..high:` runs its body for each `int` or `long` from `low` up to, but not including, `high`. It doesn't run when
`low >= high`. Bounds are evaluated once, before the first iteration. `x` can't be updated and ends with the loop. Use `_` when
the body doesn't need the number. `TypeChecker` checks the bounds and records their type. `FlowNormalizer` lowers the loop to
`OrderedStmt.Repeat` with a counter, so later stages have no separate case for it. Ranges exist only in this header.

`list<T>` is an immutable value of any length. `T` is any type except `unit`. `list<int>[1, 2]` is always a list. A plain
`[1, 2]` is a list where one is expected, such as an output, argument, field or the other side of `+` or `==`. Otherwise it's a
fixed array, and the two don't convert. `TypeChecker` settles this and records the item type in `FlowExpr.ArrayLiteral`.
Lists have `length`, indexing, `+`, `map`, `filter`, `fold`, `take` and `drop`. `take` and `drop` limit their count to the list.
`for x in xs:` goes through a list or array, evaluated once. Arrays also have `length`. Flow `==` on lists isn't supported,
but tests compare them. List functions use method syntax, so they add no names to the shared namespace.

`x => value` and `(total, x) => value` are accepted only as arguments of list functions. Functions aren't values.
`FlowNormalizer` lowers `map`, `filter`, `fold` and `for x in xs` to `OrderedStmt.Repeat`, so later stages see only loops, and
effects in a function run in list order. The verifier rejects lists.

Go represents a list as a slice that generated code never writes to. `__formosa_join` in `runtime/failure.go` copies the first
list unless its end is one of the most recent join results, whose spare capacity nobody else uses. Adding items in a loop is
therefore linear. Exported libraries always copy, because callers may use several goroutines. Block code can change its arguments,
so flows pass it copies made by `FormosaGoTypeMapping.copyLists`. The same copy turns nil slices into empty ones before JSON
encoding. JSON decoding rejects `null` for a list. `Main` can return a list but not accept one.

Use enums in ordinary flow ports, locals, tests and struct fields. Keep them out of `Main` ports,
blocks, builtins, assets and derived codecs, including through aggregates. Decode external values
explicitly and check validity before calling the typed policy. See the [flight example](examples/flight-control-system/domain.fz)
and [API adapter](examples/flight-control-system/api.fz).

After import resolution, core checks the domain and lowers cases and membership to equality and
conditional regions. Go uses distinct named types with typed constants. Z3 constrains every free
enum symbol to a declared variant, including callee outputs. Counterexamples name the variants.
Impact analysis tracks enum uses and exhaustive matches. Explicit AnTT proofs over enums
and verified block IR with enum signatures are unsupported.

## Optional flow verification

`formosa verify file.fz [--flow Name] [--timeout seconds] [--proofs FILE]` checks pure flows after parsing, import resolution and normalization. With no name it selects all resolved flows with postconditions. A focused target must have postconditions. Empty selections, invalid programs, unsupported operations, solver failures, unknown results, timeouts and counterexamples produce exit code 1. Only complete proofs produce exit code 0. The command needs no model settings, API keys, Go installation or generated artifacts. It can read matching local proof records and reproduce the Go source in memory. Ordinary builds skip verification.

### Contract language

- Pure blocks and pure flows accept `@requires` and `@ensures` metadata before the body. Each set of clauses is a conjunction. Omitting preconditions admits all inputs.
- Preconditions refer to inputs. Postconditions may refer to the output as `result` or by its explicit return label. Contracted declarations cannot name an input `result`, and declarations with postconditions cannot reuse an input name as the return label. Local bindings are outside the contract scope.
- Each clause is Boolean. The grammar supports `int`, `long`, `bool`, decimal integers, `true`, `false` and parentheses. From highest to lowest precedence the operators are unary minus, `*`, binary `+` and `-`, signed ordering, `==` and `!=`, `not`, `and`, `or` and right-associative `implies`. Literals take their width from context. Mixing integer widths is an error. Arithmetic wraps at signed 32-bit or 64-bit boundaries.
- Flow contracts also admit same-enum equality and inequality, qualified constants and membership.
  Enum values have no ordering, arithmetic or implicit conversion to integers or strings.
- `parse` checks contracts and displays them. Each clause retains its own source location. Contract operators are separate from executable flow syntax. Ordinary generation excludes contracts from prompts and artifact digests. Verified generation includes them in the IR prompt and proof identity.

### Proof boundary

Core owns typed predicates, verification conditions and symbolic execution over `OrderedFlow`. It handles scalar bindings, booleans, literals, equality, pure calls and conditional regions including normalized `match` and `do`. It rejects unannotated loops and recursion, effects, unsupported types, assets, generated callables and blocks without postconditions. It checks preconditions for satisfiability and proves each call requirement under the current path. It verifies flows with postconditions independently before using their guarantees. Other flows are inlined after checking any requirements.

Block guarantees start as assumptions. Reports list each remaining transitive assumption once after any V2 proof replay. Consistency checks reject contradictory clauses and impossible calls, but cannot establish the existence of a valid implementation for every input. V1 leaves generated implementations and backend lowering outside the proof. See [the composition example](examples/verified-composition.fz) and [the overflow counterexample](examples/verification-overflow.fz).

`modules/verifier-smt` implements the core `Verifier` interface. Its `Z3Toolchain` runs a local Z3 process with a default deadline of 10 seconds per query. The encoder uses quantifier-free bitvectors and Booleans. A property holds when the assumptions and its negation are unsatisfiable. Satisfiable queries can yield signed decimal counterexamples.

## Policy exports

`formosa export file.fz --backend go --flow Name --name packageName --out DIR` selects a pure
non-Main flow with postconditions and no preconditions. The supported ports are bool, int, long
and finite enums. Pure flow helpers, standard library blocks and pinned scalar function blocks are
supported. An absent or outdated pin falls back to the backend's bundled code, which is then pinned
in the export. A corrupt pin always fails. Each named
example on a reachable declaration runs against the staged implementation. Test-only dependencies
stay out of the release. Use one optional `--replace CALLABLE=FILE` for a contracted flow or block.
Its original body and pins leave the selection. Code supplied to export must be trusted.
Go replacements define the private callable name, prefixed with `formosa_` when it is capitalized
or reserved. Public names that collide after Go conversion are rejected.

Core owns `PolicySelection`, portable pins, test receipts, publication, verification and reporting.
`LanguageBackend.policyExporter` opts in to deterministic in-memory rendering and separate
toolchain validation. The CLI registers targets by ID. Go currently supplies the only exporter.
It emits an importable package, typed enum constants and a checked wrapper returning a value and
error. Integer widths are preserved. All Go tools run through `GoToolchain` in a temporary module.

`formosa export file.fz --from DIR --out NEW_DIR` validates the saved inventory, source fingerprints,
backend versions and evidence, then rebuilds and reruns examples with the bundled pins. Keep
`formosa.lock.json` and `_formosa/` with the release. Portable Z3 evidence retains the executable
fingerprint and timeout while removing the local installation path. Export and restore need no
provider settings. Neither updates the local cache. Treat the bundle as trusted build output.

`formosa report file.fz --export DIR` validates the release and reproduces its sources offline.
Only matching IR proofs that pass solver replay can discharge pinned block assumptions. A
hand-written replacement remains assumed and its original body cannot establish a caller proof.
The JSON report has the same layout as for a source program, with the release described in `export`.
See the [flight walkthrough](examples/flight-control-system/verification.md#export-swap-and-restore).

## Offline change impact

`formosa snapshot file.fz [--output FILE]` captures a valid resolved program. The default baseline
lives under `.formosa/snapshots/` keyed by the normalized entry path relative to the working directory.
The JSON contains declaration fingerprints, dependency edges, source locations, match coverage
and local pin references. Write a new baseline explicitly after accepting an edit.

`formosa impact file.fz [--baseline FILE] [--json] [--recheck [--timeout seconds] [--proofs FILE]]`
compares both dependency graphs. Core follows reverse edges through types, contracts, source calls,
named tests, static asset references, codecs and generation inputs. Rename edits appear as removal
and addition. The report shows one shortest explanation per affected declaration. It cannot infer
relationships hidden in prose, JSON strings or arbitrary browser code. Semantic errors after import
resolution allow a partial comparison against the saved graph. Earlier failures yield diagnostics.

The preview reads bundled Go implementations and local pins. It separates source changes, ordinary
reuse, verified reuse, proof obligations and relinking. It never calls providers, executes tests,
runs Go or updates pins. Only `--recheck` runs proof tools. Application checks use the guarantee report
inventory. Libraries include all flows and omit build predictions. Rechecks retain assumptions and
counterexamples. Snapshot fingerprints cannot discharge a proof.

## Guarantee reports

`formosa report file.fz [--json] [--require-proven NAME] [--timeout seconds] [--proofs FILE]` uses
`ProgramTrace` plus the entry flow and reachable compiler-generated callables. It includes static asset
references and excludes unused declarations and test-only dependencies. Use `verify` for library flows
outside this inventory. Both commands share the verification engine, timeout and explicit proof routing.
Reporting never loads provider settings, runs Go or tests, generates artifacts or writes the cache.

Flow checks retain individual properties, counterexamples and assumptions from symbolic execution,
including reused flow proofs. Independent targets are checked even after a failure. Reachable contracted
blocks can be replayed even under an uncontracted entry flow. Only matching evidence and successful replay
discharge an assumption. Missing, stale and corrupt evidence carry explanations. The verified generation
harness can confirm block tests. Ordinary artifacts and flow tests provide no durable test receipt.

The [JSON report](README.md#json-report) separates classification, proof, test evidence
and origin. `PROVEN` covers the supported semantics under declared preconditions. `CONDITIONAL` flows
list their remaining assumptions. `ASSUMED`, `UNCHECKED`, `TESTED` and `TRUSTED` do not satisfy a proof
requirement. `FAILED` and `INCONCLUSIVE` always fail CI. Every repeated `--require-proven` target must be
reachable and proven. JSON preserves the complete report on verification or requirement failure.
IR lowering, Go compilation and the runtime remain trusted.

## Verified block generation

`formosa crystallize file.fz --verified [--timeout seconds]` opts into V2 for every reachable block with contract metadata. A pure scalar signature and at least one postcondition are required. Uncontracted blocks, assets and effects retain normal generation. The flag does not prove flow contracts. Use `formosa verify file.fz` for those.

- The model receives the signature, interpolated description, formal clauses and executable tests. It returns zero or more `let name: type = expression` lines and a final `return expression`. Bindings are immutable and cannot shadow inputs, earlier locals or reserved words. Only inputs and previous bindings are in scope. The output type comes from the signature.
- Core checks this IR with the V1 expression checker, adding nested `if condition then value else value` only in implementation expressions. Both arms have the same type. Calls, effects, loops, mutation and arbitrary backend source are excluded. Each binding contributes a defining equality. The shared verification condition generator checks that preconditions are satisfiable and proves every postcondition with the implementation substituted for `result`.
- The Go backend retries invalid IR, solver counterexamples and harness failures within the existing ten-attempt budget. Solver errors, unknown results and contradictory preconditions fail closed. Only proven candidates reach deterministic lowering and the existing GoToolchain harness. Lowering uses fresh local names and typed variables for wrapping arithmetic. Both arms of a choice are safe to evaluate because all operations are pure and total.
- The ordinary artifact digest excludes contracts. Go uses the transitive port and test-literal struct dependencies for prompts, validation and cache keys. Ambiguous literals keep all candidates. Unresolved dependencies keep the full environment. Linking retains all program types. The backend lock can also pin a separate proof digest under the artifact shard's `proofs/<digest>.json`. This record binds the canonical IR, contract, block definition, artifact reference, semantics and IR versions, verifier configuration (including Z3 executable fingerprint and timeout), and harness success. Format 2 binds only the block’s own contract for call-free scalar IR. Cache inspection accepts only the current definition digest and proof format.
- Verified builds bypass bundled blocks and ordinary cache entries for contracted targets. Cache hits require the exact current evidence, a successful type check and identical regenerated backend files. Standalone flow verification also replays matching IR proofs with Z3 before removing assumptions. Missing, corrupt or stale evidence leaves the block assumed. No provider or Go tool runs during replay. The trust boundary includes lowering, Go compilation and runtime behavior.

## Supplied implementations

`formosa implement file.fz [NAME=FILE...] [--verified] [--timeout seconds] [--json]` fills the same slots as
`crystallize` with code written by the caller. It never loads provider settings, calls a model or edits source.

- Without files it lists reachable blocks (all blocks in a library without `Main`) that a build could not link, with the
  Go signature, types, imports, tests and any previous source. With files it checks each block alone, stores the ones that
  pass and exits 1 if any fail.
- `LanguageBackend.implementer` opts in. Core's `BlockImplementations` selects blocks, runs proofs and stores results.
  `GoBlockValidator` is the one compile-and-test check for generated and supplied Go. It also binds the exact signature
  and stops tests after 60 seconds.
- A Go file holds one top-level function and may import only `GoGenerationPrompt.Imports`, the list offered to models.
  Asset files are raw content. With `--verified` files hold scalar IR and take the V2 proof path.
- Supplied and generated blocks share the store, definition digest and lookup, so they go stale for the same changes and
  `crystallize` can regenerate a changed one. The pin's `origin` is only a label for reports and exports.
- `lock.json` keeps replaced entries under `previous`, keyed by definition digest. Commits hold `.formosa/store.lock`.
- Supplied Go is trusted input and never discharges a proof. Only replayed IR is `PROVEN`.

## Induction and explicit proofs (V3)

- Pure flows with `@ensures` can declare a single integer `@decreases` measure for direct self-recursion outside `Main`. Core proves nonnegativity on entry, each call precondition, and a strict decrease to a nonnegative value before applying the induction hypothesis. Mutual recursion and forward calls remain unsupported. Ordinary execution does not enforce annotations or guarantee stack space.
- An explicit final `loop` producing the output uses one or more `@invariant` clauses plus `@decreases`. Loop proof bindings have distinct names separate from inputs, output and `result`. Initialize them with scalar literals or inputs. Core checks entry, an arbitrary invariant state, all reachable back edges and each exit separately. Nested loops and combined loop and recursion proofs are unsupported.
- Resolve flow contract references after import resolution. Supported aggregate inputs are one level of structs with scalar fields or fixed arrays of 1 to 256 scalar elements. Contract projections use literal indices. Each dynamic `int` index is bounds-checked by a proof under the current path before selection is lowered to scalar choices. Return values and verified block IR remain scalar.
- Attach `@proof NAME` to an individual flow postcondition and pass `--proofs FILE` to use the experimental `modules/verifier-antt` checker. Core's `Verifier.route` sends these conditions to the explicit checker. Z3 handles reachability, consistency, termination, invariant checks, unmarked goals and cached block replay. Explicit proof results are never stored in the block CAS. No provider is called. A required proof cannot fall back to Z3.
- Formosa constructs theorem statements and checks restricted terms in fresh projects with caches disabled. See the [AnTT guide](modules/verifier-antt/README.md) for pinning, kernel selection and supported proof terms. Generated executables have no proof tool dependency.

## Native distribution

The Apple Silicon archive includes the GraalVM native CLI in `bin/formosa`, a private SDK under
`toolchains/go` and a pinned solver at `toolchains/z3/bin/z3`. `NativeDistribution` resolves both
relative to the real executable path, including when the CLI is symlinked. `GoToolchain` isolates
packaged builds from the user's Go configuration, workspace and C compiler.

`Z3Toolchain` honors a nonempty `FORMOSA_Z3_PATH` first. Otherwise packaged builds use the private
solver and report a damaged installation if it is missing. JVM and standalone development builds use
`z3` on `PATH`. Bundled solver fingerprints depend on executable contents and remain stable across
installation paths. Both flow verification and verified generation use this resolution. Generated
applications have no solver dependency. See the [packaging guide](scripts/README.md).

## Agent skill distribution

The [Formosa skill](skills/formosa/SKILL.md) teaches agents to author applications outside this checkout.
The CLI embeds `skills/formosa/` in the JAR and native image. `formosa install-skill <skills-directory>`
copies it to `<skills-directory>/formosa/` without initializing project settings or contacting a provider.
Use `--force` to replace modified bundled files. See the [installation examples](README.md#install-the-agent-skill).

When language, runtime or CLI behavior changes, update the relevant skill references alongside this file.
Keep each fenced `fz` example independently parseable. Register new skill files in
[`SkillInstaller`](modules/cli/src/main/scala/entrypoint/SkillInstaller.scala).
`sbt "cli/testOnly entrypoint.SkillInstallerSuite"` checks the installed copy against this repository
and parses the examples with their imports.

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
- `formosa build` links only cached, bundled and static content. It reports every reachable block without an
  implementation, and never loads provider settings or calls a model.
- Raw mode must not make the terminal non-blocking, because stdout shares it. Signals restore the terminal.
- Failed test comparisons print both values. Exported policy tests keep their pinned output format.
- Runtime builtins use the Go standard library where available. The terminal module includes raw mode and timed key reads.

## Agent Hints
The most useful mental shortcuts for agents working here are:

- If a change affects syntax, inspect `lang/parser/*`, `ProgramDef.scala`, normalization, code generation, and tests together.
- If a change affects execution semantics, inspect both `FlowNormalizer.scala` and the selected backend linker/generator path, not just the parser.
- If a change affects generation behavior, check prompt construction, prompt interpolation, crystallization middleware, cache digests, and stdlib bundling.
- If a change affects builtins or effects, inspect the backend runtime library, linker integration, and `.fz` parsing.
- If a change affects developer-facing behavior, remember the CLI surface is `parse`, `snapshot`, `impact`, `verify`, `report`, `export`, `test`, `build`, `implement`, `crystallize`, `run`, `install-skill`, and `bundle-stdlib`.
