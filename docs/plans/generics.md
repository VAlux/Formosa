# Generic Flows and Structs Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A flow or struct can have type parameters and flows can take functions, so library authors write a helper once.

**Architecture:** `TypeChecker` checks each generic flow once, with `T` as an opaque type. It records the solved types
on each call and what the body needs from `T`. `TypeNeeds` checks those needs at the calls. A new `Specializer` then replaces generic flows and structs with concrete copies. Effects, normalization, proofs and Go
generation run after it and see only concrete types.

**Tech Stack:** Scala 3, fastparse, MUnit, Go through `GoToolchain`, Tree-sitter.

**Spec:** [docs/roadmap/02-generics.md](../roadmap/02-generics.md)

## Global Constraints

- Existing programs keep the same fingerprints and generated Go. `CheckerGoldenSuite` must pass **without**
  `FORMOSA_UPDATE_GOLDEN`, except for lines of a source file that the task edits on purpose.
- A type parameter is only a name. The grammar accepts nothing else there, so anything more is an ordinary syntax error.
- A need that a type doesn't meet is reported at the call, never inside the generic flow.
- Type parameters start with a capital letter. A type argument can be any type except `unit`.
- There is no `firstOr<int>(...)` call syntax. An unsolved parameter is an error that suggests a type on the binding.
- Stop with an error after 10,000 copies.
- No function value and no type parameter reaches effects, `FlowNormalizer`, the verifier or Go.
- Only `GoToolchain` starts `go` or `gofmt`. Use Scaladoc for documentation and no new banner comments.
- Work on the branch `generics`. Each task ends with `sbt test` passing and one commit with a short imperative subject.

## Names used by several tasks

| Name | Form |
| --- | --- |
| Concrete flow and struct | `firstOr<int>`, `Pair<int, string>`. This is also the text in messages |
| Go names | `firstOr_int`, `Pair_int_string` |
| Copy with a function input | `count<int>#1`, numbered in the order found. In Go `count_int_f1` |

A concrete struct is an ordinary `StructDef` with the name `Pair<int, string>`, and its type is `Named("Pair<int, string>")`
without arguments. Later stages therefore need no change to look it up.

## Review Focus

1. **A struct that holds `bytes`, compared in a flow.** The error names the type and is at that line, not from Go. (Task 1)
2. **`[]` or `0` as the only evidence for `T`.** `firstOr([], 0)` without an expected type gives `int` from the literal, but
   `firstOr([], [])` reports `T` and suggests a type. (Task 3)
3. **A generic flow in a module, called from another file**, such as `lists.firstOr(xs, 0)`, also with a private helper. (Task 3)
4. **A function that uses a local value or a loop variable**, and one whose parameter has the same name as a value inside the
   generic flow. The copy uses the caller's value. (Task 5)
5. **A test that passes a printing function to a pure generic flow.** It is rejected at its line like any effectful test. (Task 5)

---

### Task 1: Compare structs, arrays and lists in flows

**Files:**
- Create: `modules/backend-go/src/main/scala/backend/go/compiler/GoEquality.scala`
- Modify: `modules/core/src/main/scala/lang/types/TypeTable.scala`, `modules/core/src/main/scala/lang/types/TypeChecker.scala`,
  `modules/core/src/main/scala/lang/model/flow/FlowOperator.scala`,
  `modules/backend-go/src/main/scala/backend/go/compiler/{FlowGoSourceGenerator,TestHarnessGenerator}.scala`
- Test: `modules/core/src/test/scala/{TypeCheckerSuite,OperatorSuite}.scala`,
  `modules/backend-go/src/test/scala/StructuredFlowGoGeneratorSuite.scala`, `RandomProgramSuite.scala`

**Interfaces:**
- Produces: `TypeTable.equatable(tpe: FormosaType): Boolean`. True for numbers, `bool`, `string`, `html` and enums, and for
  structs, arrays and lists that hold only these. False for `bytes` and `unit`.
- Produces: `GoEquality.render(left: String, right: String, tpe: FormosaType, structs: Map[String, StructDef]): String`, a Go
  condition moved from `TestHarnessGenerator.renderEquality`. It evaluates each side once and loops over arrays.

- [ ] **Step 1: Write failing checker tests.** With the inputs of `TypeCheckerSuite`, accept `p == p`, `xs != [1]` and
  `[p] == [p]` for `output = "bool"`. For a struct `Blob` with the field `data: bytes`, reject `b == b` with
  `Operator '==' can't compare Blob, because it holds bytes`. Change the case at `OperatorSuite.scala:101`, which
  expects `t == t` on a struct to fail, so that it passes.
- [ ] **Step 2: Write a failing Go test** that runs a flow comparing nested structs with lists: equal values, a different last item,
  different lengths, two empty lists, and `!=` of each.
- [ ] **Step 3: Run both and see them fail.** `sbt "testOnly TypeCheckerSuite OperatorSuite StructuredFlowGoGeneratorSuite"`
- [ ] **Step 4: Implement.** In `TypeChecker.infer`, `Eq` and `Ne` ask `table.equatable` instead of `resultType`. Tests keep comparing
  `bytes`. `renderBinary` uses `GoEquality` for structs, arrays and lists, and keeps `(a == b)` for every other type, so existing
  Go is unchanged.
- [ ] **Step 5: Add structural `==` to `RandomProgramSuite`**, and a verifier test that a contracted flow with struct `==` is
  reported as unsupported.
- [ ] **Step 6: Run `sbt test`**, then commit `Compare structs, arrays and lists in flows`.

### Task 2: Generic structs

**Files:**
- Create: `modules/core/src/main/scala/lang/types/Specializer.scala`
- Modify: `FormosaType.scala`, `Flow.scala` (`StructDef`), `ParserKit.scala`, `SourceReader.scala`, `NameResolver.scala`,
  `TypeTable.scala`, `TypeChecker.scala`, `TypeDependencies.scala`, `ProgramBuilder.scala`, `ProgramDef.scala`, `Fingerprint.scala`,
  `FormosaGoTypeMapping.scala`
- Test: create `modules/core/src/test/scala/GenericSuite.scala`, `modules/backend-go/src/test/scala/GenericGoSuite.scala`

**Interfaces:**
- Produces: `FormosaType.Named(name: String, args: List[FormosaType] = Nil)`, which renders `Pair<int, string>`, and
  `FormosaType.Param(name: String)`, which renders `T`.
- Produces: `StructDef(name, fields, params: List[String] = Nil)`.
- Produces: `TypeTable.fields(tpe: FormosaType.Named): Option[List[FieldDef]]`, with type arguments filled in. All field lookups in
  `TypeChecker` use it.
- Produces: `Specializer(table: TypeTable, limit: Int = 10000).run(flows: List[Flow]): Either[List[TypeError], Specialized]` and
  `Specialized(flows: List[Flow], structs: List[StructDef], tests: List[Flow])`. `tests` is empty until Task 3.
- Produces: `ProgramDef.source: SourceDefs`, with `SourceDefs(flows: List[Flow], structs: List[StructDef])` as checked, before
  specialization. `flows` and `structs` stay concrete.

- [ ] **Step 1: Write failing tests.** Accept `struct Pair<A, B>`, `p: Pair<int, string> = {first: 1, second: "a"}`, `p.first`,
  `{p with first: 2}`, `list<Pair<int, string>>`, and a literal without a type, which gives `Pair<int, string>`. Reject, each at its
  line:

| Program | Message |
| --- | --- |
| `x: Pair = ...` | `'Pair' needs 2 types, such as Pair<A, B>` |
| `Pair<int>` | `'Pair' needs 2 types, found 1` |
| `Pair<int, unit>` | `A type argument can't be unit` |
| `struct Pair<a>` | `Type parameter 'a' must start with a capital letter` |
| `struct Pair<A, A>` | `Type parameter 'A' appears more than once` |
| A parameter named like a declared type or constant | `Type parameter 'Entry' has the same name as another declaration` |
| `@derives json` in a generic struct | `A generic struct can't derive json` |
| A builtin with a type parameter | `Only a flow or struct can have type parameters` |

- [ ] **Step 2: Write a failing Go test** that builds and compares `Pair<int, string>` and `Pair<Pair<int, int>, list<string>>`,
  and derives JSON for an ordinary struct with a `Pair<int, string>` field.
- [ ] **Step 3: Run `sbt "testOnly GenericSuite GenericGoSuite"`** and see them fail.
- [ ] **Step 4: Parse and resolve.** `NameResolver` leaves type parameters in scope alone and resolves the names in type arguments.
  `Fingerprint` omits `params` when it is empty, as it does for bindings without a type.
- [ ] **Step 5: Check and specialize.** Run `Specializer` in `ProgramBuilder.build` after `lowerRawFlows` and before
  `inferFlowEffects`. It rewrites every type, including `NodeInfo.tpe`, `Method.result`, `Format.types` and
  `StructUpdate.struct`. Skip it when the flows have errors.
- [ ] **Step 6: Go names.** `sanitizeTypeName("Pair<int, string>")` gives `Pair_int_string`. If two declarations get one Go name, report
  `'Pair<int, string>' and 'Pair_int_string' have the same name in generated code`.
- [ ] **Step 7: Run `sbt test`**, then commit `Add generic structs`.

### Task 3: Generic flows

**Files:**
- Modify: `RawAst.scala` (`RawFlow`), `Flow.scala`, `FlowExpr.scala`, `SourceReader.scala`, `FlowLowering.scala`, `TypeTable.scala`
  (`Signature`), `TypeChecker.scala`, `Specializer.scala`, `ProgramBuilder.scala`, `Fingerprint.scala`, `TestRunner.scala`
- Create: `modules/core/src/main/scala/lang/types/TypeSolver.scala`
- Test: `GenericSuite.scala`, `GenericGoSuite.scala`, `ModuleSuite.scala`

**Interfaces:**
- Consumes: `FormosaType.Param`, `Specializer` and `Specialized` from Task 2.
- Produces: `params: List[String] = Nil` on `RawFlow`, `Flow` and `Signature`.
- Produces: `FlowExpr.Call(callId, callee, args, types: List[FormosaType] = Nil)`. The checker sets `types`, and `Fingerprint`
  ignores it.
- Produces: `TypeSolver(params: List[String])` with `solve(declared: FormosaType, found: FormosaType): Either[String, Unit]`,
  `apply(tpe: FormosaType): FormosaType` and `open: List[String]`. It matches types exactly.

- [ ] **Step 1: Write failing solver tests through `GenericSuite`** for the order in the spec: arguments that aren't literals, then the
  expected type, then remaining literals. Use `flow firstOr<T>(items: list<T>, fallback: T) -> item: T`:

| Call | Result |
| --- | --- |
| `firstOr(names, "none")` | `string` |
| `b: long = firstOr([], 0)` | `long` |
| `firstOr(longs, 0)` | `long`, and `0` becomes a `long` |
| `firstOr([], 0)` | `int` |
| `firstOr([n], 0)` with `n: long` | `long`, because the items aren't literals |
| `x = firstOr([], [])` | Error: `Can't tell which type 'T' of 'firstOr' is. Write it on the binding, such as x: list<int> = ...` |
| `firstOr(names, 1)` | Error: `Expected string for 'fallback' of 'firstOr', found int` |

- [ ] **Step 2: Write failing rule tests.** In a generic flow, reject `x.name`, `x[0]`, `for y in x` and `x match`
  on a `T`, with messages such as `'T' can be any type, so it has no field 'name'`, at the line of the generic flow and also when
  nothing calls it. Reject a recursive call with other types, a generic `Main`, a generic exported policy, and contracts on a generic flow. Accept a contracted
  flow that calls a generic one.
- [ ] **Step 3: Write a failing Go test** that compares `firstOr` with hand-written copies for `int`, `string` and a struct. The results
  are equal, and so is the Go code after renaming. Add a call through a module with a private generic helper.
- [ ] **Step 4: Run the three suites** and see them fail.
- [ ] **Step 5: Implement checking.** `calling` infers non-literal arguments, solves, then checks every argument against the solved
  input type. Until Task 4, every operator on a `T` is an error in the generic flow.
- [ ] **Step 6: Implement copying.** Start from flows without parameters and from all tests, and follow calls until no new combination
  appears. After `limit` copies report `'grow' needs more than 10000 copies for different types` at the call. Test the
  limit with `limit = 10` and nested pairs.
- [ ] **Step 7: Run tests of generic flows.** `Specialized.tests` holds one flow per generic flow that has tests, with the generic name and
  concrete test bodies. Add it to `ProgramDef` as `genericTests: List[Flow] = Nil`. `TestRunner` runs these starting from the
  callees of the tests, because such a flow has no body of its own.
- [ ] **Step 8: Run `sbt test`**, then commit `Add generic flows`.

### Task 4: Operators on `T`

**Files:**
- Create: `modules/core/src/main/scala/lang/types/TypeNeeds.scala`
- Modify: `TypeChecker.scala`, `TypeTable.scala`, `Specializer.scala`, `ProgramBuilder.scala`, `Flow.scala`
  (`Show[Flow]`)
- Test: `GenericSuite.scala`, `GenericGoSuite.scala`, `RandomProgramSuite.scala`

**Interfaces:**
- Consumes: `TypeTable.equatable` from Task 1, `Call.types` and `TypeSolver` from Task 3.
- Produces: `enum Use { Operator(op: FlowOperator), Negate, SortKey, Text, WholeNumber }` and
  `Need(use: Use, on: FormosaType, through: Option[String] = None)`. `on` can contain a parameter, as in `list<T>`.
- Produces: `TypeTable.supports(tpe: FormosaType, use: Use): Boolean`, the one place with these rules.
- Produces: `Flow.needs: List[Need] = Nil`, filled by the checker and left out of fingerprints.
- Produces: `TypeNeeds(table: TypeTable).check(flows: List[Flow]): (List[Flow], List[TypeError])`. It visits callees first, puts the
  types of each call into the callee's needs, reports the ones a concrete type doesn't meet, and adds the rest to the caller.

- [ ] **Step 1: Write failing tests** with `largest<T>` from the spec and `flow top<T>(items: list<T>, start: T) -> r: T`, which calls it.

| Program | Result |
| --- | --- |
| `largest(xs, 0)`, `largest(names, "")` | Accepted |
| `largest([p], p)` | `'largest' uses '>' on T, but Point doesn't support it`, at the call |
| `top([p], p)` | `'top' uses '>' on T through 'largest', but Point doesn't support it`, at the call of `top` |
| `flow same<T>(a: T, b: T)` with `a == b`, for a struct that holds `bytes` | `'same' uses '==' on T, but Blob doesn't support it` |
| `a % b` on a `T`, called with `double` | `'rest' uses '%' on T, but double doesn't support it` |
| `f"{x}"`, `sortBy(x => x)`, `-x` and `x + 1` on a `T` | Accepted for `int`, rejected for `Point` |
| `x + 5000000000` or `x + 1.5` on a `T` | An error in the generic flow, because not every number type can hold it |

  Several unmet needs of one parameter at one call give only the first error. A generic flow that nothing calls has no error from
  its needs.
- [ ] **Step 2: Write a failing Go test** that runs `largest` on `int`, `double` and `string`, and a `quotient<T>` that divides by
  zero on `int` and `float`. The results match the concrete flows.
- [ ] **Step 3: Run the suites** and see them fail.
- [ ] **Step 4: Implement.** The checker records a need instead of the Task 3 error. An operator keeps its usual result: `T` for
  arithmetic and `bool` for comparison. `ProgramBuilder` runs `TypeNeeds` after `lowerRawFlows` and before `Specializer`, also on
  tests. The copy widens each literal with `FlowOperator.widen`.
- [ ] **Step 5: Show the needs in `formosa parse`** as `needs=T: >, ==`, only for flows that have some.
- [ ] **Step 6: Let `RandomProgramSuite` generate generic flows** with operators on `T`.
- [ ] **Step 7: Run `sbt test`**, then commit `Infer what generic flows need from their types`.

### Task 5: Functions as inputs

**Files:**
- Modify: `FormosaType.scala`, `ParserKit.scala`, `NameResolver.scala`, `TypeChecker.scala`, `Specializer.scala`,
  `ProgramBuilder.scala`
- Test: `GenericSuite.scala`, `GenericGoSuite.scala`

**Interfaces:**
- Produces: `FormosaType.Function(inputs: List[FormosaType], output: FormosaType)`, which renders `(int, string) -> bool`.
- Consumes: `Specializer` from Task 3. A flow with a function input is copied even without type parameters.

- [ ] **Step 1: Write failing tests** with `flow count<T>(items: list<T>, wanted: (T) -> bool) -> total: int`. Accept
  `count(xs, x => x > n)`, `count(xs, isEven)` and passing `wanted` on to another flow. The types of a function's inputs come from the
  other arguments, and its result can solve a parameter, as in `apply<A, B>(value: A, f: (A) -> B) -> result: B`.
- [ ] **Step 2: Write failing rejections.** A function type as an output, struct field, list item, binding, or input of `Main`, a builtin
  or an asset gives `Only a flow input can be a function`. So does storing or returning `wanted`. A function with the wrong
  number of inputs is an error at its line.
- [ ] **Step 3: Write failing Go and effect tests.** Cover review focus 4 and 5. A flow that passes a printing function has the effect
  of printing, and `count` with `@effects` for its own body still agrees with it.
- [ ] **Step 4: Run the suites** and see them fail.
- [ ] **Step 5: Implement.** The copy replaces each call of the input with the function's body in a `Do` that binds its parameters.
  Local values it uses become extra inputs with fresh names. Two calls with equal functions and types share one copy. Compare
  `@effects` on the source flow, where a call to a function input adds nothing. Copies carry only inferred effects.
- [ ] **Step 6: Run `sbt test`**, then commit `Accept functions as flow inputs`.

### Task 6: Impact, editors and documentation

**Files:**
- Modify: `ProgramDependencies.scala`, `Main.scala` (`parse` output), `editors/tree-sitter-formosa/grammar.js` and its generated `src/`,
  `editors/zed/extension.toml`, `examples/leaderboard.fz`, `CAPABILITIES.md`, `README.md`, `CHANGELOG.md`, `ROADMAP.md`,
  `docs/roadmap/02-generics.md`, `docs/plans/batteries-included.md`, the Formosa skill in `skills/`
- Test: `modules/cli/src/test/scala/entrypoint/ImpactCliSuite.scala`, `editors/tree-sitter-formosa/test/corpus/generics.txt`

**Interfaces:**
- Consumes: `ProgramDef.source` from Task 2.

- [ ] **Step 1: Write failing impact tests.** A generic flow is one entry. Editing it, or a function passed to it, affects every
  caller. `reachable` is true if any copy is reachable from `Main`.
- [ ] **Step 2: Build the graph from `program.source`** and map each copy back to its generic flow. Run `ImpactCliSuite`.
- [ ] **Step 3: Extend the grammar** with type parameters, type arguments and function types, following
  [the editor guide](../../editors/README.md). `npm test` and `editors/neovim/test.sh` pass.
- [ ] **Step 4: Use a generic helper in `leaderboard.fz`.** The file gets shorter, and `formosa test` and `formosa build` pass on it. Update
  only its lines in the golden file.
- [ ] **Step 5: Update the documents.** Move milestone 2 to done in `ROADMAP.md`, and list nothing as breaking unless a test had to
  change.
- [ ] **Step 6: Run `sbt test`**, commit `Document generic flows and structs`, then commit the Zed revision separately as
  `Pin Zed to the generics grammar`.
