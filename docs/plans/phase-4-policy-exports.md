# Phase 4 implementation plan — portable policy exports

Formosa should let a team export one typed policy, replace its implementation and check the
result using the same workflow for every backend. **Go is the first supported target.** A later
Rust, C or Java backend should be able to supply its own public API, source layout and toolchain
without changing the policy declaration, verification rules or release format.

**Status.** Implemented for Go. The one open item is measuring adoption in a real service, listed in the
[release checklist](#release-checklist). The [flight walkthrough](../../examples/flight-control-system/verification.md#export-swap-and-restore)
has the commands and measurements.

Differences from the original plan

- Unpinned standard library blocks use the code bundled with the backend. Builds never write local
  pins for them, so requiring a pin made any policy that calls `lte` or `add` impossible to export.
- `PolicySelection` walks the graph itself instead of calling `ProgramTrace.fromRoots`. It must
  reject unsupported dependencies with a call path and stop at a replaced body.
- Proof credit for a restored block requires the same solver build and timeout. A different Z3
  binary reports the proof as stale. Flow proofs are always recomputed and have no such limit.
- The clean-machine fixtures use empty caches and new directories on one host. They do not cover
  moving a bundle between operating systems.

**Outcome.** An existing Go service imports a package for
[`canTransition`](../../examples/flight-control-system/domain.fz). Its caller, the Formosa
declaration, all four contract clauses and both named examples stay unchanged across a switch to
hand-written Go and back. A reviewer can identify the selected code, see which examples ran and
require the corresponding Formosa proof before releasing the package.

## Go acceptance scenario

Run the following commands from a scratch copy of the flight
example with an existing Go module in `service/`. Keep the replacement source outside the output.

```sh
formosa export domain.fz --backend go --flow canTransition --name policy --out service/policy
formosa report domain.fz --export service/policy --require-proven canTransition
cp -R service/policy saved-policy

formosa export domain.fz --backend go --flow canTransition --name policy --out service/policy \
  --replace canTransition=manual/transition.go
formosa report domain.fz --export service/policy --require-proven canTransition --json

formosa export domain.fz --from saved-policy --out service/policy
formosa report domain.fz --export service/policy --require-proven canTransition
```

Run the same Go consumer after each export. It calls
`policy.CanTransition(policy.FlightStatusScheduled, policy.FlightStatusDelayed)` and handles
the returned `(bool, error)`. The middle **report** is expected to exit 1.

| Selection | Examples | Independent Go matrix | Report for `canTransition` | Proof gate |
| --- | --- | --- | --- | --- |
| Generated from the flow | 2 pass | 36 pairs, 7 allowed | `PROVEN` after Z3 checks all four clauses | 0 |
| Hand-written Go | 2 pass | Same decisions | `ASSUMED`, with the missing proof explained | 1 |
| Restored original | 2 pass | Same decisions | Original release digest and fresh `PROVEN` result | 0 |

The matrix catches changes outside the four guarantees. Keep it independent of code generation
and proof, as in the [flight checks](../../examples/flight-control-system/verification.md).

## Shared export interface

Add an optional `def policyExporter: Option[PolicyExporter] = None` to
[`LanguageBackend`](../../modules/core/src/main/scala/lang/backend/LanguageBackend.scala).
Keep the existing executable linker and test runner available independently. Use the existing
[`BackendId`, `GeneratedArtifact` and `GeneratedFile`](../../modules/core/src/main/scala/lang/backend/GeneratedArtifact.scala)
types for backend identity, pinned blocks and source files respectively.

| Owner | Responsibilities |
| --- | --- |
| `modules/core` | Select dependencies and examples, resolve pins, stage files, write the lock and evaluate evidence. |
| Backend module | Map types, validate bindings, emit sources and tests, invoke tools and return results. |
| `modules/cli` | Register backends by ID, select the exporter and render diagnostics and reports. |

Scala interface in `lang.backend`

```scala
trait PolicyExporter:
  def formatVersion: Int
  def loweringVersion: String
  def trustedInfrastructure: List[String]
  def render(request: ExportRequest): Result[ExportSources]
  def check(request: ExportRequest, staged: Path): Result[List[ExampleResult]]
```

- Resolve a backend-independent `PolicySelection` first. It contains the root, reachable typed
  declarations, contracts, examples and the name of any replaced callable. Then bind the selection
  to one backend in an `ExportRequest` with a logical name and an implementation per callable.
  Each implementation is a source flow, a pinned block for that backend or a replacement with
  supplied files. Core treats replacement contents as opaque. The backend checks the binding
  against the Formosa signature.
- `render` is deterministic and runs in memory. It validates backend support and returns separate
  release and test-only file lists. Core checks relative paths, collisions and reserved metadata
  paths before writing. Offline reporting can reproduce the output without running `check`.
- `check` compiles and runs the staged sources and examples. Return results keyed by callable
  and test name. Core rejects missing, duplicate, extra or failed results, checks the release files
  stayed unchanged and creates receipts. Only core decides whether evidence satisfies a proof gate.

### Adding another backend

Implement the exporter in the target's `LanguageBackend`, register it in the CLI and run the
shared tests plus a consumer test in that language. The following mappings are illustrative. Only the Go
row is in scope for Phase 4.

| Backend | Meaning of `--name policy` | Example consumer surface |
| --- | --- | --- |
| Go | Package | `policy.CanTransition` |
| Rust | Module | `policy::can_transition` |
| C | Header and symbol prefix | `policy_can_transition` |
| Java | Class name derived from the logical name | `Policy.canTransition` |

Each backend must preserve integer widths and nominal enum domains, validate external values
and document how callers receive errors. Reject unsupported signatures before publishing files.
Changing target requires a fresh export. Reuse the Formosa source and examples across languages.
Artifacts, hand-written bindings and test receipts belong to a specific target.

## Design decisions

- **Start with the existing flow.** Go generation here means deterministic lowering of a typed
  flow. Enums are legal on flows and excluded from block signatures and verified block IR.
  Preserve the transition table as the default implementation. Select the replacement at export
  time without new syntax or edits to the application.
- **Prove what was selected.** A flow proof checks the Formosa body. It cannot establish a
  replacement's behavior, even if every example passes. Rechecking a restored flow means
  reproducing its Go source and running the solver again. Separately exercise stored IR proof
  replay with a pinned scalar block. The flight flow alone would never test the block cache.
- **Keep the service in control.** Emit an importable source package into a dedicated directory
  under the host module. Leave `go.mod`, HTTP, wire decoding and deployment to the service.
  The package needs no Formosa executable, solver or model at runtime.
- **Limit the first release.** Select one pure, non-`Main` flow with postconditions and at most
  one replacement in its reachable closure. Support `bool`, `int`, `long` and enum ports, pure flow
  helpers and locally pinned scalar function blocks. Reject unsupported dependencies with a call
  path. Defer effects, assets, codecs, aggregate ports, external dependency management and proving
  arbitrary host-language source.
  Existing application builds and unqualified commands retain their current semantics.

## Delivery order

### 1. Resolve a policy independently of Main and the target language

- [x] In core, expose a named-root operation over
  [`ProgramTrace.fromRoots`](../../modules/core/src/main/scala/lang/ProgramTrace.scala).
  Resolve after imports, type checking and normalization. Keep the root in the inventory.
  Collect referenced types including enum variants in expressions. Track test-only dependencies
  separately so they can run without entering the deployed package.
- [x] Share one immutable selection across export, testing and reporting. A replacement must name a reachable
  pure flow or function block with `@ensures`. Stop traversing its displaced body and preserve
  its signature, contract and tests. Reject unknown, duplicate, ambiguous or unused selections.
- [x] Add the optional exporter and shared data types in core. In `CLI.scala` and `Main.scala`,
  use one registry keyed by backend ID. Require `--backend` for a fresh export. For `--from`
  and `report --export`, read the ID and exporter version from the lock before opening storage.
  Reject unknown backends, missing exporters and incompatible versions. Never silently select Go.
- [x] Pass the resolved backend to `BlockStorage` and the offline report path. Replace the direct
  `GoBackend` choice in `Main.offlineVerification` with an injected backend, preserving the current
  default for source-only commands. Bypass provider settings and the completion client. Resolve
  missing generated dependencies as errors.

**Exit check.** Resolve `domain.fz` without `Main`, application settings or cached blocks.
Include `FlightStatus` and `canTransition`. Exclude `filterFlightsJson`, UI, HTTP and unrelated types.

### 2. Implement the first exporter in Go

- [x] Expose `GoPolicyExporter` from [`GoBackend`](../../modules/backend-go/src/main/scala/backend/go/GoBackend.scala).
  Interpret `--name` as the Go package name. Keep Go naming, file rules, signatures and errors
  in `backend-go`. Parameterize `GoSourceTemplateEngine` and the Go file template, keeping
  `main` as the executable default. Reuse `StructuredFlowGoGenerator` and `FormosaGoTypeMapping`.
  Keep internal names private and check collisions after Go name conversion. Emit no CLI entrypoint.
- [x] Generate a public wrapper, a distinct named Go type per enum and prefixed typed constants.
  In package mode map internal enum names to the same public types used by the hand-written file.
  Map Formosa integers to `int32` and `int64`. Check enum membership before dispatch, including
  values made by explicit Go casts. Check any enum result before returning it. Return an error on
  invalid values. Initially reject exported roots with `@requires` until the wrapper can enforce them.
- [x] Add an external consumer in a temporary Go module. Extend
  [`GoToolchain`](../../modules/backend-go/src/main/scala/backend/go/compiler/GoToolchain.scala)
  for package tests and consumer builds. Route every Scala invocation of Go tools through it.

**Exit check.** The consumer imports the package, checks the existing 36-pair matrix and rejects
invalid statuses. A different enum type fails to compile. Existing executable generation stays green.

### 3. Substitute one implementation and run the same examples

- [x] Parse `--replace CALLABLE=PATH` in the CLI. Bind the input to the selected callable in
  core and delegate language-specific validation to the exporter. For Go, accept one
  project-supplied file in the target package. For the flight example require
  `func canTransition(from, to FlightStatus) bool`. Emit the same public wrapper for both choices.
  Compile against the exact function type. Reject wrong packages, conflicting symbols, build
  constraints and external dependencies. Treat the file as trusted executable input. A matching
  type cannot establish purity or termination.
- [x] Adapt `TestHarnessGenerator` and `TestRunner` to render package tests from the selected
  declarations' named examples. Run them with the exact staged sources for either choice.
  Keep test helpers out of the release. Record test names, results, test input digest and the
  selected release digest. A declaration with zero examples has no passing receipt.
- [x] Stage in a sibling directory and publish only after compilation and tests succeed. Use
  fresh output directories until step 4 supplies the ownership and integrity checks for replacement.

**Exit check.** Both correct implementations pass the same examples and consumer checks. An
always-false replacement fails the named positive example. A replacement that also allows
Delayed to InAir passes both examples but fails the independent consumer matrix.

### 4. Record the release and support offline restoration

- [x] Write a versioned `formosa.lock.json` at the export root. Include the selected flow, logical
  name, backend ID, exporter format and lowering versions, typed signature and enum domains,
  separate body, contract and test fingerprints, implementation origins, file digests, test
  receipts and any block and proof references.
  Bind the release digest to the backend ID, versions, name and a sorted inventory of relative
  paths and exact file bytes. Keep receipts and the lock outside that digest. Exclude machine
  paths, credentials, provider configuration and cache history.
- [x] Allow an in-place swap only for an owned output with a matching inventory. Refuse unknown
  files and preserve the previous package on failure. Test a failed swap followed by a successful
  build of the unchanged consumer against the previous package.
- [x] Copy just the required original artifacts and evidence into `_formosa/` under the export.
  Reuse `CasRepository` and `BlockStorage` inspection for block pins. Preserve the original
  artifact bytes for proof matching. Let the exporter deterministically adapt pinned source
  for its library layout, such as changing a Go package clause. Check the resulting files
  independently. Store replacement inputs separately from generated artifacts. Never overwrite
  a local proof pin when switching implementations.
- [x] Make `--from` exclusive with fresh selection flags. Validate against the current resolved
  source and use only the saved selection, artifacts and evidence. Rebuild in staging and rerun
  examples. Reject incompatible versions, stale source, missing files, digest mismatches, unsafe
  paths, symlinks and any unlisted files. Never fall back to another cache entry or generation.
- [x] Use a second fixture with a pure wrapper around the
  [`clamp` block](../../examples/verified-clamp.fz). Seed a valid IR artifact and proof locally
  through test helpers. Copy only the source and export to a different path with empty
  `.formosa/`, no credentials and a failing provider stub. Exercise ordinary and verified pins.
  Swap only `clamp` for hand-written Go and restore the verified pin. Keep the wrapper unchanged.

**Exit check.** Restore both fixtures without a model call. Compare emitted Go bytes and pin
identities across directories. Mutate each evidence layer independently and assert diagnostics.
Digests establish consistency. Release authenticity still depends on the team's trusted build.

### 5. Bind reports and CI to the exported package

- [x] Add `report --export DIR` using the shared selection and read-only bundle inspection.
  Reproduce generated files in memory and compare the entire release before assigning proof
  credit. Avoid backend toolchains, test execution, provider settings and writes. A mismatch fails
  the report even when the original source verifies.
- [x] Extend `ProgramVerifier.Session` and `VerificationConditionGenerator` so an overridden
  declaration is opaque. Check contract consistency and caller preconditions, then assume the
  replacement's postconditions. Never verify or inline the displaced body in this session.
  Propagate assumptions through actual proof dependencies, including reused flow proofs.
- [x] Update `GuaranteeReporter` and `ReportRenderer`. Show the backend ID, release digest, implementation
  origin, test receipt and proof outcome separately in text and versioned JSON. A hand-written
  contracted target is `ASSUMED`. A proved caller relying on it is `CONDITIONAL` and names it.
  Neither satisfies `--require-proven`. Preserve failure JSON and existing source-only schema v1.
  Use schema v2 for export reports and include the selected root even on a failed proof gate.
- [x] For generated flows rerun verification. For pinned verified blocks require matching
  definition, artifact, IR, contract, verifier configuration and successful solver replay.
  Check the original artifact with the selected backend's `lower` before adapting it for export.
  An exporter that lacks verified IR lowering must reject verified pins with a diagnostic.
  Missing, stale or corrupt evidence must explain the loss of proof. Include the selected
  exporter's trusted infrastructure, including lowering, compiler and runtime for Go.
  A receipt alone never discharges a claim.

**Exit check.** Automate the three-row scenario and a transitive caller in the CLI suite.
Require each target separately. Verify that a stale receipt, a copied proof from a different
selection or a changed solver configuration cannot give false credit. Check that restoring
the original verified block actually invokes the verifier.

## Release checklist

- [x] Run shared MUnit tests with both Go and a test-only exporter that emits multiple files
  with different extensions and no package declaration. Exercise selection, replacement, test
  receipts, restore and report. Use the existing `DummyBackend` to test unsupported exports.
  Verify that switching backend IDs or exporter versions invalidates a saved selection, even
  with identical source bytes. A report must never call `check`.
- [x] Add MUnit coverage in core for selection and assumptions, in `backendGo` for package
  generation and replacement, and in `cli` for clean restoration, JSON, exit codes and rollback.
  Run `sbt test` with Go and Z3 available. Use deterministic fixtures throughout.
- [x] Publish the consumer, replacement and reproduction steps alongside the flight example.
  Update `README.md`, `CAPABILITIES.md` and the bundled Formosa skill when the commands ship.
  Explain that plain `verify`, `report` and `impact` describe source. Release CI must check the
  exported package and archive its lock and report with the service build.
- [x] Record swap and restore time, caller edits, example and matrix results, proof status, reused
  artifacts and model calls. Mark Phase 4 complete only after both clean-machine fixtures and the
  proof rejection demonstration pass.
- [ ] Record the initial integration effort for a team adopting one policy in an existing service.
