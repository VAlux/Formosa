# Formosa Capabilities

## Project description

Formosa compiles UTF-8 `.fz` programs to native executables. The compiler resolves imports,
checks types and effects, normalizes flows into ordered operations and links the dependencies
of `Main` with backend runtime functions. The binary lives under `.formosa/build/<backend>/main`.
Source defines all user logic.

## Effects

Use a flow for both calculations and actions. Formosa infers the union of the effects of all calls,
including nested expressions, branches and other flows. An optional `@effects` declaration must match
that set exactly. Adding a new kind of I/O to a helper changes its callers' inferred effects.

```fz
@import std/runtime/terminal.fz

flow announce(count: int) -> unit
  @effects terminal.write
  printLine(f"{count} items")

flow Main(count: int) -> unit
  announce(count)
```

Here both flows have the `terminal.write` effect. A flow may return a value while performing I/O.
Keep contracts and executable tests on pure flows. Isolate I/O in callers.

## Source syntax

Use `.fz` for programs and imports. Declarations start in column one with `const`, `enum`, `struct`,
`builtin`, `flow`, `asset` or `static asset`. `private` can precede `flow`. Indent bodies by two spaces per level. Metadata
precedes the body. Named `test <name>` cases follow the body at the same indentation with assertions one level
deeper. Standalone `//` comments are allowed outside literal assets. See [README.md](README.md).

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
The editor workflow is independent of SBT.

## Language Capabilities That Matter Most
The source language currently supports these major concepts:

- `const` declarations for number, string and Boolean literals, usable in flows, contracts and tests
- closed `enum` types with named variants, exhaustive matching and finite membership
- `Struct` declarations for named product types
- type parameters on flows and structs, and functions as flow inputs
- `static asset` declarations with literal bodies that become part of the binary
- `asset` declarations: inline HTML templates with typed inputs, which return `html`
- `Builtin` declarations for capabilities implemented by backend runtime functions
- file-backed web assets exposed as deterministic generated callables
- `Flow` definitions for user-authored executable logic
- fixed-size homogeneous arrays, and lists of any length
- typed scalars like `int`, `long`, `float`, `double`, `string`, `bool`, `html` and `unit`
- imports via top-level `@import`, including bundled `std/...` modules
- module names via top-level `@module strings`, so that importers write `strings.length(name)`
- file-backed `@asset` prelude directives for serving real HTML, CSS, and JavaScript from Formosa. With inputs, the file
  is a template
- struct-local `@derives <format> as <encoder>[, <decoder>]` directives for deterministic codec callables; `json`
  is currently the supported format
- flow expressions including nested calls, field access, indexing, `if`, `do`, `loop`, arithmetic, comparison and boolean operators, and scalar-literal `match`
- callable tests using flow-style setup, including `var` and `:=`, plus top-level `expect ...` assertions that read the
  current values
- array and list indexes checked at run time: a program or flow test stops with the source line, and the terminal is restored after
  any runtime failure. Exported Go libraries use Go's own check

The standard library lives under `modules/core/src/main/resources/stdlib`. Flows implement reusable
logic and builtins expose backend primitives. File assets and derived codecs produce typed callables.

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
| `map`, `filter`, `fold`, `sortBy` | `filter` needs `bool`. The function in `fold` gives the type of the first value. The key in `sortBy` is a number or `string` |

Expressions that must share a type, such as operands, branches and items, take it from the first one that isn't only number
literals or `[...]`. The others are checked against it. If all are number literals, the widest type wins.

| Statement | Rule |
| --- | --- |
| `x = e` | `x` gets the type of `e`, which can't be `unit`. Binding the name again starts a new value |
| `x: T = e`, `var x: T = e` | `e` is checked against `T`. Works in flows, tests, `do:` and `loop` bindings |
| `var x = e`, `x := e` | Updates are checked against the first value. A literal in a `var` that is the output takes the output type |
| Output | Every flow with an output assigns it |
| `expect a == b` | Operand rules apply. Tests also compare `bytes` |

Flows can call flows, and structs can use structs, that are declared later. Cycles are errors, except for direct recursion with
`@decreases`. Effects are inferred in call order.

`NodeInfo` holds the position and type of a source node outside equality and `productIterator`, so neither can change a
fingerprint. A pass that rebuilds a node must pass on `node.info`. `CheckerGoldenSuite` records example digests and
`RandomProgramSuite` compiles random programs that follow these rules.

## Templates

`html` is finished markup, and no string becomes `html` by itself. Templates return it, a static asset with
`@content-type text/html` can declare it, and `trustedHtml(text)` from `std/foundation/html.fz` converts a string without
escaping. `htmlText(page)` gives the string back, for example in tests. `httpSendHtml` takes `html`. `Main` inputs and JSON can't
use it.

`asset card(title: string) -> html` has the template as its body. `@asset page.html as page(title: string)` reads it from a
file. A `.css` or `.js` file returns `string`. Templates only insert values. Loops and conditions belong in flows, which pass
`html` or `list<html>` to a template.

| Placeholder | Where it works |
| --- | --- |
| `{{ title }}` | String, number or `bool` in text or a quoted attribute, escaped. Dotted field paths work |
| `{{ rows }}` | `html` or `list<html>` in text, inserted as it is |
| `{{json task}}` | A value as JSON in a script, outside quotes. In text and quoted attributes it's also escaped |
| `{{ styles() }}` | A static asset, included when the program is built. Works anywhere, also in styles and in other static assets |

`TemplateScanner` follows the HTML and script context of each placeholder. `parse` rejects a value where escaping isn't enough:
styles, comments, tag names, attributes without quotes, `style`, `srcset`, `srcdoc` and `on*` attributes, and script strings. Errors
point to the placeholder, in the source or in the template file. A link that a value starts can be relative or use `http`,
`https` or `mailto`. Any other becomes `#` at run time.

## Modules

`@module strings` names a file. Its flows, builtins, structs, enums, constants, assets and derived functions then have
full names such as `strings.length`. Files without `@module` share one namespace, as they always did.

- **Inside the module**, own names need no prefix. They win over shared names from imported files.
- **An importer always writes the prefix**, also in types (`list<files.Stat>`) and contracts. `case` lines and `in {...}` take
  plain variants, as for any enum. An importer sees the modules that it imports itself, plus those that an imported file without
  `@module` collects. A module sees shared names only from files that it imports.
- **A local value hides a module** with the same name. The checker says so when the prefix was probably meant.
- **A `private flow`** is visible only in its file. `private` also works in files without `@module`, but the name must still be
  unique there.
- **Assets can use static assets of a module** with `{{ pages.styles() }}`. In a static asset, text such as
  `{{ user.name() }}` stays as it is unless a module `user` is loaded.
- **Two loaded modules can't have one name.** A module name has letters and digits and starts with a lowercase letter.
- **Adding a declaration to a module can't break an importer.** A struct value without a written type therefore never means a
  struct that needs a prefix. Names in the shared namespace can't start with a module's name and an underscore, because Go
  code uses `strings_length`. An enum can't have the name of an imported module.

`SourceReader` puts the module in front of declared names, so merging, reports, `impact` and `--flow` all use full names.
References stay as written until `NameResolver` looks them up in the `NameScope` of their file. The type checker, contracts and
backends see only full names. Exported policies join the parts in Go style, such as `RulesClearance`.

**Put new library functions only in named modules.** `std/strings.fz` is the first. A pure
builtin such as `strings.length` is listed in `BuiltinParser` and implemented in `go/runtime/strings.go`. The older `std/foundation` files keep
their names until an announced release removes them.

## Constants

`const Limit = 28000` names one number, string, `true` or `false` literal. Expressions, types and enum variants aren't
accepted as values. Constants follow the [module rules](#modules) of other declarations and are imported with
them. Inputs, outputs and local bindings hide a constant with the same name.

`NameResolver` replaces uses with the literal before `TypeChecker` runs, so the type follows each context exactly as a
literal does. `ContractTypeChecker` does the same in contracts, which accept only whole numbers and Booleans. Later stages,
including proofs, see the resolved values. Impact analysis tracks constant uses. Constants cannot appear in case patterns, array sizes or contract indexes.

## Finite policies

Declare an `enum` with one distinct, payload-free identifier per indented line. The type is nominal.
Use `FlightStatus.Delayed` in expressions and tests. Pattern names and the members of
`status in {Delayed, Departed}` resolve against the operand type. Membership takes a nonempty list
of distinct variants, evaluates its operand once and binds more tightly than `not`, `and` and `or`.
Every enum match lists each variant exactly once, without `default`. Scalar match rules are unchanged.

Flow operators bind in the order unary `-`, `* / %`, `+ -`, one comparison, `not`, `and`, `or`. Operands share one type.
A number literal takes the type of the other side or its destination. Integers wrap, and
dividing or taking a remainder by zero gives zero for every numeric type. `+` also joins strings. `%` needs integers.
Ordering needs numbers or strings, which compare by Unicode code point. Equality accepts every type that holds no `bytes`.
Structs, arrays and lists are equal if everything in them is.
`FlowNormalizer` folds constant arithmetic with the same rules. The verifier maps operators to contract terms and reports `/`, `%` and strings as unsupported.

`f"{won} won"` is an interpolated string in flows and flow tests. Braces hold any inline expression of type `int`,
`long`, `float`, `double`, `bool` or `string`, including calls and nested strings. `{{` and `}}` are literal braces, and other
escapes match plain strings. Decimals print without an exponent, with the fewest digits that read back as the same value, so
`2.0` gives `2`. There are no width or precision options. The parser produces `FlowExpr.Format`, `TypeChecker` checks and
records the part types, and `FlowNormalizer` lowers it to `+` with `OrderedAtom.Text` around numbers and Booleans. Scanners that
run before the expression grammar must use `ParserKit.maskStrings`, because braces can contain quotes. Plain strings keep literal braces.

### Type parameters and functions as inputs

```fz
struct Pair<A, B>
  first: A
  second: B

flow count<T>(items: list<T>, wanted: (T) -> bool) -> total: int
  total = items.filter(x => wanted(x)).length
```

- **Parameters** start with a capital letter and can't share a name with a visible type or constant. A type argument is any type
  except `unit`. Written types always have all their arguments, as in `Pair<int, string>`.
- **Calls never list types.** `TypeChecker` takes them from arguments that show their type, then from the expected type, then from
  literals, then from the results of functions. Numbers that share a parameter agree on the widest type. A parameter that stays
  open is an error. A struct literal without a type works the same way.
- **A `T` can only be moved around**, compared or calculated with. It has no fields, items or `match`. `TypeNeeds` works out from
  the checked body which operators `T` needs, and each call checks its types. The error is at the call, also when the operator is
  in another generic flow. There are no named constraints. A whole number that fits an `int` can be a `T`.
- **A function type** such as `(T) -> bool` is allowed only for a flow input. `Main`, builtins and assets can't have one. Pass
  `x => x > limit`, or the name of a flow, builtin or asset. The flow can only call the function or pass it on.
- **Effects follow the function.** `@effects` covers the flow's own body, and the caller also has the effects of what it passes.
- **Limits.** These flows can't have contracts or call themselves. A generic struct can't derive `json`, but an ordinary struct with
  a `Pair<int, string>` field can.

After checking, `Specializer` makes a concrete copy for each set of types, such as `count<int>`, and `ConcreteStructs` does the same
for structs. A copy with functions contains their bodies, gets the values that they use as extra inputs, and has a number, as in
`count<int>#1`. The build stops after 10,000 copies, or at a type whose name has over 10,000 characters. Effects of copies, normalization, proofs and Go see only copies, so no
`Param`, `Applied` or `Function` type reaches them. `ProgramDef.source` keeps the declarations as written, for `parse` and
`impact`, where a generic flow is one entry. In Go the names are `count_int__f1` and `Pair_int_string`. If two names become equal,
`parse` reports both, also when one is a local value that would hide the copy.

### Struct updates and statements

`{value with field: x}` copies a struct and replaces the named fields. The value before `with` is evaluated once and doesn't
change. `TypeChecker` checks field names and types and records the struct. `FlowNormalizer` lowers the update to a full
struct value.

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
Lists have `length`, indexing, `+`, `map`, `filter`, `fold`, `sortBy`, `take` and `drop`. `take` and `drop` limit their count
to the list. `sortBy` orders items by the key that its function gives, smallest first. Items with equal keys keep their order.
`for x in xs:` goes through a list or array, evaluated once. Arrays also have `length`. List functions use method syntax, so they add no names to the shared namespace.

`x => value` and `(total, x) => value` are accepted only as arguments of list functions. Functions aren't values.
`FlowNormalizer` lowers `map`, `filter`, `fold` and `for x in xs` to `OrderedStmt.Repeat`, so later stages see only loops, and
effects in a function run in list order. `sortBy` collects its keys in such a loop, then `OrderedAtom.Sorted` passes them to
`__formosa_sort` in `runtime/sort.go`. Only programs, tests and exports that sort get this file. The verifier rejects lists.

Go represents a list as a slice that generated code never writes to. `__formosa_join` in `runtime/failure.go` copies the first
list unless its end is one of the most recent join results, whose spare capacity nobody else uses. Adding items in a loop is
therefore linear. Exported libraries always copy, because callers may use several goroutines. Lists use array-shaped JSON
encoding. JSON decoding rejects `null` for a list. `Main` can return a list but not accept one.

Use enums in ordinary flow ports, locals, tests and struct fields. Keep them out of `Main` ports,
builtins, assets and derived codecs, including through aggregates. Decode external values
explicitly and check validity before calling the typed policy. See the [flight example](examples/flight-control-system/domain.fz)
and [API adapter](examples/flight-control-system/api.fz).

After import resolution, core checks the domain and lowers cases and membership to equality and
conditional regions. Go uses distinct named types with typed constants. Z3 constrains every free
enum symbol to a declared variant, including callee outputs. Counterexamples name the variants.
Impact analysis tracks enum uses and exhaustive matches. Explicit AnTT proofs over enums
are unsupported.

## Optional flow verification

`formosa verify file.fz [--flow Name] [--timeout seconds] [--proofs FILE]` checks pure flows after parsing, import resolution and normalization. With no name it selects all resolved flows with postconditions. A focused target must have postconditions. Empty selections, invalid programs, unsupported operations, solver failures, unknown results, timeouts and counterexamples produce exit code 1. Only complete proofs produce exit code 0. The command needs no model settings, API keys, Go installation or generated artifacts. Ordinary builds skip verification.

### Contract language

- Pure flows accept `@requires` and `@ensures` metadata before the body. Each set of clauses is a conjunction. Omitting preconditions admits all inputs.
- Preconditions refer to inputs. Postconditions may refer to the output as `result` or by its explicit return label. Contracted declarations cannot name an input `result`, and declarations with postconditions cannot reuse an input name as the return label. Local bindings are outside the contract scope.
- Each clause is Boolean. The grammar supports `int`, `long`, `bool`, decimal integers, `true`, `false` and parentheses. From highest to lowest precedence the operators are unary minus, `*`, binary `+` and `-`, signed ordering, `==` and `!=`, `not`, `and`, `or` and right-associative `implies`. Literals take their width from context. Mixing integer widths is an error. Arithmetic wraps at signed 32-bit or 64-bit boundaries.
- Flow contracts also admit same-enum equality and inequality, qualified constants and membership.
  Enum values have no ordering, arithmetic or implicit conversion to integers or strings.
- `parse` checks and displays contracts. Each clause retains its own source location.

### Proof boundary

Core owns typed predicates, verification conditions and symbolic execution over `OrderedFlow`. It handles scalar bindings, booleans, literals, equality, pure calls and conditional regions including normalized `match` and `do`. It rejects unannotated loops and recursion, effects, unsupported types, assets and generated callables. It checks preconditions for satisfiability and proves each call requirement under the current path. It verifies flows with postconditions independently before using their guarantees. Other flows are inlined after checking any requirements.

`modules/verifier-smt` implements the core `Verifier` interface. Its `Z3Toolchain` runs a local Z3 process with a default deadline of 10 seconds per query. The encoder uses quantifier-free bitvectors and Booleans. A property holds when the assumptions and its negation are unsatisfiable. Satisfiable queries can yield signed decimal counterexamples.

## Policy exports

`formosa export file.fz --backend go --flow Name --name packageName --out DIR` selects a pure
non-Main flow with postconditions and no preconditions. The supported ports are bool, int, long
and finite enums. The selected dependencies must be pure flows. Each named
example on a reachable declaration runs against the staged implementation. Test-only dependencies
stay out of the release. Use one optional `--replace CALLABLE=FILE` for a contracted flow.
Its original body leaves the selection. Code supplied to export must be trusted.
Go replacements define the private callable name, prefixed with `formosa_` when it is capitalized
or reserved. Public names that collide after Go conversion are rejected.

Core owns `PolicySelection`, test receipts, publication, verification and reporting.
`LanguageBackend.policyExporter` opts in to deterministic in-memory rendering and separate
toolchain validation. The CLI registers targets by ID. Go currently supplies the only exporter.
It emits an importable package, typed enum constants and a checked wrapper returning a value and
error. Integer widths are preserved. All Go tools run through `GoToolchain` in a temporary module.

`formosa export file.fz --from DIR --out NEW_DIR` validates the saved inventory, source fingerprints,
backend versions and evidence, then rebuilds and reruns examples. Preserve the lock and any replacement files.

`formosa report file.fz --export DIR` validates the release and reproduces its sources offline.
A hand-written replacement remains assumed. The original flow body cannot prove the replacement correct.
The JSON report has the same layout as for a source program, with the release described in `export`.
See the [flight walkthrough](examples/flight-control-system/verification.md#export-swap-and-restore).

## Offline change impact

`formosa snapshot file.fz [--output FILE]` captures a valid resolved program. The default baseline
lives under `.formosa/snapshots/` keyed by the normalized entry path relative to the working directory.
The JSON contains declaration fingerprints, dependency edges, source locations and match coverage.

`formosa impact file.fz [--baseline FILE] [--json] [--recheck [--timeout seconds] [--proofs FILE]]`
compares both dependency graphs. Core follows reverse edges through types, contracts, source calls,
named tests, static asset references, and codecs. Rename edits appear as removal
and addition. The report shows one shortest explanation per affected declaration. It cannot infer
relationships hidden in prose, JSON strings or arbitrary browser code. Semantic errors after import
resolution allow a partial comparison against the saved graph. Earlier failures yield diagnostics.

The preview distinguishes source edits, proof obligations and relinking. Only `--recheck` runs proof tools. Application checks use the guarantee
inventory. Libraries include all flows and omit build predictions. Rechecks retain assumptions and
counterexamples. Snapshot fingerprints cannot discharge a proof.

## Guarantee reports

`formosa report file.fz [--json] [--require-proven NAME] [--timeout seconds] [--proofs FILE]` uses
`ProgramTrace` plus the entry flow and reachable compiler-generated callables. It includes static asset
references and excludes unused declarations and test-only dependencies. Use `verify` for library flows
outside this inventory. Both commands share the verification engine, timeout and explicit proof routing.
Reporting does not execute Go or tests.

Flow checks retain individual properties, counterexamples and assumptions from symbolic execution,
including reused flow proofs. Independent targets are checked even after a failure.

The [JSON report](README.md#json-report) separates classification, proof, test evidence
and origin. `PROVEN` covers the supported semantics under declared preconditions. `CONDITIONAL` flows
list their remaining assumptions. `ASSUMED`, `UNCHECKED`, `TESTED` and `TRUSTED` do not satisfy a proof
requirement. `FAILED` and `INCONCLUSIVE` always fail CI. Every repeated `--require-proven` target must be
reachable and proven. JSON preserves the complete report on verification or requirement failure.
IR lowering, Go compilation and the runtime remain trusted.

## Induction and explicit proofs (V3)

- Pure flows with `@ensures` can declare a single integer `@decreases` measure for direct self-recursion outside `Main`. Core proves nonnegativity on entry, each call precondition, and a strict decrease to a nonnegative value before applying the induction hypothesis. Mutual recursion and forward calls remain unsupported. Ordinary execution does not enforce annotations or guarantee stack space.
- An explicit final `loop` producing the output uses one or more `@invariant` clauses plus `@decreases`. Loop proof bindings have distinct names separate from inputs, output and `result`. Initialize them with scalar literals or inputs. Core checks entry, an arbitrary invariant state, all reachable back edges and each exit separately. Nested loops and combined loop and recursion proofs are unsupported.
- Resolve flow contract references after import resolution. Supported aggregate inputs are one level of structs with scalar fields or fixed arrays of 1 to 256 scalar elements. Contract projections use literal indices. Each dynamic `int` index is bounds-checked by a proof under the current path before selection is lowered to scalar choices. Return values remain scalar.
- Attach `@proof NAME` to an individual flow postcondition and pass `--proofs FILE` to use the experimental `modules/verifier-antt` checker. Core's `Verifier.route` sends these conditions to the explicit checker. Z3 handles reachability, consistency, termination, invariant checks, and unmarked goals. A required proof cannot fall back to Z3.
- Formosa constructs theorem statements and checks restricted terms in fresh projects with caches disabled. See the [AnTT guide](modules/verifier-antt/README.md) for pinning, kernel selection and supported proof terms. Generated executables have no proof tool dependency.

## Native distribution

The Apple Silicon archive includes the GraalVM native CLI in `bin/formosa`, a private SDK under
`toolchains/go` and a pinned solver at `toolchains/z3/bin/z3`. `NativeDistribution` resolves both
relative to the real executable path, including when the CLI is symlinked. `GoToolchain` isolates
packaged builds from the user's Go configuration, workspace and C compiler.

`Z3Toolchain` honors a nonempty `FORMOSA_Z3_PATH` first. Otherwise packaged builds use the private
solver and report a damaged installation if it is missing. JVM and standalone development builds use
`z3` on `PATH`. Bundled solver fingerprints depend on executable contents and remain stable across
installation paths. Generated
applications have no solver dependency. See the [packaging guide](scripts/README.md).

## Agent skill distribution

The [Formosa skill](skills/formosa/SKILL.md) teaches agents to author applications outside this checkout.
The CLI embeds `skills/formosa/` in the JAR and native image. `formosa install-skill <skills-directory>`
copies it to `<skills-directory>/formosa/` without initializing project settings.
Use `--force` to replace modified bundled files. See the [installation examples](README.md#install-the-agent-skill).

When language, runtime or CLI behavior changes, update the relevant skill references alongside this file.
Keep each fenced `fz` example independently parseable. Register new skill files in
[`SkillInstaller`](modules/cli/src/main/scala/entrypoint/SkillInstaller.scala).
`sbt "cli/testOnly entrypoint.SkillInstallerSuite"` checks the installed copy against this repository
and parses the examples with their imports.

## Behavioral Boundaries And Invariants
When editing this codebase, preserve these core assumptions unless the task is explicitly changing the language/runtime contract:

- Formosa is source-first: `.fz` is the canonical program representation.
- `Main` is the entrypoint flow and drives binary output behavior.
- Flow effects are inferred from callees unless explicitly constrained by `@effects`.
- Runtime operations declare their effects. Pure primitives expose no effects.
- Static assets support HTML, CSS and JavaScript. They are part of the binary, which reads no files for them.
- `{{ name() }}` includes a static asset in another one or in a template. `parse` rejects unknown names and cycles. All other
  text in a static asset stays as it is, including `${...}` and `{{ name }}`.
- Templates never insert a string without escaping. `trustedHtml` is the only way around it.
- Flow tests require pure dependencies. Imported standard library tests run separately in the compiler suite.
- CLI argument parsing currently supports scalar `Main` inputs, not structs or arrays.
- `formosa build` compiles directly from the resolved source.
- Raw mode must not make the terminal non-blocking, because stdout shares it. Signals restore the terminal.
- Failed test comparisons print both values. Exported policy tests keep their pinned output format.
- Runtime builtins use the Go standard library where available. The terminal module includes raw mode and timed key reads.

## Agent Hints
The most useful mental shortcuts for agents working here are:

- If a change affects syntax, inspect `lang/parser/*`, `ProgramDef.scala`, normalization, code generation, and tests together.
- If a change affects execution semantics, inspect both `FlowNormalizer.scala` and the selected backend linker/generator path, not just the parser.
- If a change affects builtins or effects, inspect the backend runtime library, linker integration, and `.fz` parsing.
- Keep CLI help, tests and the installed skill aligned with public commands.
