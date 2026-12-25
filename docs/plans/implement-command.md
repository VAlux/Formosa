# `formosa implement` design

Today a new block needs a configured model provider, even when the person or agent writing the program could write the
Go themselves. `formosa implement` lets the caller supply the code. Formosa checks it, records where it came from and
uses it in every later build.

**Status.** Implemented.

**Outcome.** With no provider settings, an agent writes a program with a new block, implements the block, fixes a
failing test from the reported values and runs the program. A clean checkout then builds the same program without
implementing anything again.

**Guiding rule.** `implement` and `crystallize` are two ways to fill the same slot. A supplied block uses the same store,
digest, cache lookup and imports as a generated one, and either command can replace the other's code after the block
changes. The only difference is the origin shown in reports.

## Commands

```sh
formosa implement main.fz                              # list the blocks that need code
formosa implement main.fz twice=twice.go               # check and store one block
formosa implement main.fz twice=twice.go slug=slug.go  # or several
formosa implement main.fz clamp=clamp.ir --verified    # prove the block, then store it
```

| Option | Meaning |
| --- | --- |
| `--json` | Print a versioned JSON result on standard output, including for errors |
| `--verified` | Read each file as [scalar IR](../../CAPABILITIES.md#verified-block-generation) and prove its contract with Z3 |
| `--timeout N` | Seconds per solver query with `--verified`. The default is 10 |

The command never loads provider settings, calls a model or edits a `.fz` file.

- **Listing** exits 0 for a valid program, even if work remains. `build` is the command that fails on missing code.
- **Storing** checks each block separately. Passing blocks are stored and failing ones are reported, so a retry only
  needs the failures. The exit code is 1 if any block fails.
- The list covers blocks reachable from `Main`, or every block in a library without `Main`. Any declared block can be
  implemented by name. Unknown names, duplicates, static assets and blocks that ship with Formosa are errors.

### The loop for an agent

1. Write the `.fz` file and run `formosa parse`.
2. Run `formosa implement main.fz --json` and write one file for each listed block.
3. Submit the files. Fix the ones that fail and submit those again.
4. Run `formosa test main.fz`, then `formosa build main.fz`.

### List output

Each entry has everything needed to write the code, so the agent doesn't need to know how Formosa maps types to Go.

```json
{
  "schemaVersion": 1,
  "program": "double.fz",
  "backend": "go",
  "blocks": [{
    "name": "twice",
    "kind": "block",
    "state": "missing",
    "source": { "path": "double.fz", "line": 1 },
    "description": "Return the input multiplied by two.",
    "signature": "func twice(n int32) int32",
    "types": "",
    "imports": ["bytes", "encoding/json", "..."],
    "requires": [],
    "ensures": [],
    "tests": [{ "name": "positive number", "source": "expect twice(21) == 42" }],
    "canVerify": false,
    "previous": null
  }]
}
```

`state` is `missing`, `stale` or `corrupt`, matching the existing `EvidenceState`. For a stale block, `previous` holds the
last stored source, so a small change to the description doesn't mean starting again. The agent must submit it again even
if it is unchanged. Formosa can't tell whether old code still fits a new description.

### Result output

```json
{
  "schemaVersion": 1,
  "results": [
    { "name": "twice", "status": "stored", "testsPassed": 2, "proof": null, "ref": "sha256:…", "warnings": [] },
    { "name": "slug", "status": "rejected", "stage": "tests",
      "diagnostics": [{ "message": "…", "source": { "path": "main.fz", "line": 5, "column": null } }],
      "failedTests": [{ "test": "spaces", "expect": "expect slug(\"A b\") == \"a-b\"", "actual": "\"a b\"", "expected": "\"a-b\"" }],
      "counterexample": null }
  ]
}
```

`stage` is `source`, `build`, `tests` or `proof`. A proof failure includes the counterexample. A block without tests is
stored with a warning that it was only compiled.

## What a file may contain

**A Go file** holds one top-level function with the listed signature. The package clause is optional. Formosa formats the
file and stores it as `package main`, which the linker and exporter already expect.

| Rule | Reason |
| --- | --- |
| One top-level declaration besides imports. Put helpers inside the function | All blocks link into one package, so two helpers with the same name break the build |
| Only the imports offered to models | A model can regenerate the block later under the same rules |
| No `//go:` directives, build constraints or cgo | Same rule as `export --replace` |
| The exact listed signature | A block without tests would otherwise fail only when linking |

- The list is `bytes`, `encoding/json`, `fmt`, `html`, `math`, `os`, `strconv`, `strings`, `time` and `unicode/utf8`. Define it
  once and use it for the prompt, `implement` and the generated file header. Report any other import by name.
- The list doesn't prove that a block is pure, since it includes `os` and `time`. Reports must keep treating purity as trusted.

**An asset file** holds the raw HTML, CSS or JavaScript for an `asset` block. Formosa checks that it isn't empty and
stores it under the existing asset path.

**An IR file** (`--verified`) uses the existing `let` and `return` language. Eligibility, proof and lowering are the same as
for `crystallize --verified`.

## Trust

**Supplied code is trusted code.** Checking a block compiles and runs it with the user's permissions, as `go test` would.
Only submit code you would run yourself. Stop a check after 60 seconds so an endless loop fails cleanly.

**The same agent can write the block, its tests and its code.** Passing tests then show consistency, not correctness.
These rules keep that visible.

- Every result says how many tests ran.
- Reports give the block the origin `supplied`, next to the existing `generated` and `verifiedIR`.
- Supplied Go never counts as proven. If a flow relies on its contract, the block is `ASSUMED` and the flow is
  `CONDITIONAL`, exactly as for generated Go. Only IR that passes solver replay is `PROVEN`.
- `impact` already shows edits to tests and contracts, and `--require-proven` still gates CI.

| | `implement` | `export --replace` |
| --- | --- | --- |
| Applies to | Every build in the project | One exported package |
| Target | Any block, including effects and assets | One contracted flow or block |
| Enums | Not needed, since blocks can't use them | Supported |

## Storage changes

Supplied code goes into the existing content-addressed store under the existing definition digest. `build`, `test`,
`crystallize` and `export` then find it without changes to how they choose code. Three parts of the store need work.
All three apply to generated code too.

### 1. Record the origin in the pin

A stored artifact's metadata is written once, by whoever stores those bytes first. If a model and an agent produce the
same code, the second origin would be lost. Put `origin` in the block's `lock.json` entry instead. An entry without
it means `generated`, so existing locks stay valid.

### 2. Keep earlier code

`lock.json` has one entry per block name. Two programs in one directory that each define `parse` differently replace each
other's entry, and editing a description loses the link to the old code. Keep replaced entries under `previous`, keyed by
definition digest, and check them after the current entry. Undoing an edit then restores its implementation, whether it was
supplied or generated.

```json
"twice": {
  "ref": "sha256:…", "defHash": "…", "origin": "supplied",
  "previous": { "<defHash>": { "ref": "sha256:…", "defHash": "…", "origin": "generated" } }
}
```

### 3. Make updates safe to run in parallel

Agents often run commands at the same time. `lock.json` is read, changed and rewritten without a lock, so two commands can
lose a pin. Hold a file lock for the whole commit and replace `lock.json` with an atomic move. This also fixes the
problem for `crystallize`.

### When a block goes stale

The rules are the ones generated blocks follow today.

| Change | Stored code | Proof |
| --- | --- | --- |
| Description, signature, tests or a struct type it uses | Stale | Stale |
| Only `@requires` or `@ensures` | Still valid | Stale |
| A Formosa release that changes the model prompt or backend ABI | Stale | Stale |

For stale code, `crystallize` has the model write a new version, `implement` lists the block and accepts a new file, and
`build` stops and names the block. After a Formosa upgrade, supplied code may need to be submitted again. The list
includes the previous source to make that quick.

### Sharing the code

`.formosa/` is usually ignored by Git, so supplied code would exist on only one machine. **Recommendation:** commit the
store and ignore everything else, including `config.yaml`, which can contain credentials.

```gitignore
.formosa/*
!.formosa/backends/
.formosa/backends/*/history/
```

This adds no second copy to keep in sync, and Formosa already checks each stored file against its digest. The cost is long
paths in code review and possible merge conflicts in `lock.json`. The alternative is a readable folder of Go files
beside the program, which needs its own lookup, ownership and staleness rules. Start with the store and reconsider if
reviewers struggle with it.

## Effect on other commands

| Command | Change |
| --- | --- |
| `build` | The missing block message also suggests `formosa implement` |
| `test` | None. Flow tests can use supplied blocks |
| `crystallize` | None. It reuses matching code from either command and generates a new version when the block has changed |
| `crystallize --verified` | None. A contracted block without a matching proof is generated again, so supplied Go is replaced and supplied IR is reused |
| `report` | Shows the origin `supplied` in text and JSON. No other field changes |
| `export` | Copies `origin` into the portable pins and lists the origin in the export lock |
| `impact` | Uses the same lookup, so a matching supplied block isn't predicted to need generation |

## Code changes

Core must not learn about Go. Add an optional capability to `LanguageBackend`, as `policyExporter` does.

```scala
trait BlockImplementer:
  def describe(block: BlockDef, structs: List[StructDef]): ImplementationRequest
  def check(block: BlockDef, structs: List[StructDef], source: String): Result[CheckedImplementation]
```

| Where | Change |
| --- | --- |
| `core/lang/backend` | `BlockImplementer`, its data types and `def implementer: Option[BlockImplementer] = None` |
| `core/lang/compiler` | `BlockImplementations`, which selects blocks, calls the backend, runs proofs and stores results |
| `core/versioning/cas` | The three storage changes, in `CasRepository` and `BlockStorage`. `BlockDigests` stays the same |
| `core/lang/verification` | `BlockEvidence` carries the origin to `GuaranteeReporter` |
| `backend-go` | `GoBlockImplementer`. Move harness building and running out of `LLMCompiler` so both paths use the same check |
| `GoToolchain` | List a file's imports with `go list`, and an optional time limit for running a harness |
| `cli` | `ImplementCommands` and a renderer. Create `Core` with a client that fails if called, as `build` does |

- Read imports with `go list -f '{{join .Imports "\n"}}' file.go`, which avoids writing a Go parser.
- Check the signature with a line such as `var _ func(int32) int32 = twice` in the harness, as `binding.go` does in exports.
- Find extra declarations by scanning the formatted file, skipping comments and raw strings.

## Order of work

| Step | Change | Size |
| --- | --- | --- |
| 1 | Locked, atomic pin updates | S |
| 2 | `origin` and `previous` in pins | S |
| 3 | Shared harness check, signature check and time limit | M |
| 4 | `implement` for Go blocks, with listing and `--json` | M |
| 5 | Assets and `--verified` | S |
| 6 | Origin in `report` and `export`, and the new message in `build` | S |
| 7 | Agent skill, docs and the end-to-end check | S |

Steps 1 and 3 are useful alone. Step 4 is the first version an agent can use. This work can go ahead alongside the
remaining [language steps](language-ergonomics.md), which change the parser rather than the store.

### Checks

- **Step 1.** Many parallel commits to different blocks keep every pin.
- **Step 2.** Supplied and generated code go stale for the same changes. Undoing an edit restores either one. Two programs with
  the same block name keep their own code. Locks from the current release still load.
- **Step 3.** Existing generation tests pass unchanged. A block without tests and with the wrong signature is rejected.
- **Step 4.** Cover a passing block, a failing test, a build error, a disallowed import, a second declaration, an endless loop,
  a bundled block and a mix of passing and failing files. Use a provider client that fails if called.
  Then change a supplied block and check that `crystallize`, with a stub provider, generates and pins a new version.
- **Step 5.** Wrong IR gives a counterexample. Correct IR makes the block `PROVEN` in `report`.
- **Step 6.** A flow that relies on supplied Go stays `CONDITIONAL` and fails `--require-proven`. Exporting and restoring keeps
  the origin.
- **Step 7.** Run the **Outcome** at the top of this page, including the clean checkout.

In step 7, also update `CAPABILITIES.md`, `README.md`, `CHANGELOG.md` and the rule in `AGENTS.md`, so agents may run
`implement` as they may run `build`. The skill should suggest `implement` first and `crystallize` only when the user wants
a configured model to write the code. No step needs `crystallize`.

## Left for later

- Reading a file from standard input, and implementing flows.
- Durable test receipts, which would let supplied and generated Go both be reported as `TESTED`.
- A command that removes old stored code.
- More imports, such as `sort` and `regexp`. Add them for both commands together. This changes the prompt, so stored blocks
  go stale once.
- TypeScript or Python implementations. The backend interface allows them, but no such backend exists.

## Decisions to confirm

1. **Should teams commit the store?** The plan says yes. A folder of Go files is easier to review but adds a second source
   of truth.
2. **Should a block without tests be stored?** The plan says yes, with a warning, because effect blocks often have none. The
   stricter choice is to reject pure blocks without tests.
