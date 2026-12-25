# Contracts and verification

## Decide what to prove

Run `formosa verify main.fz` to check all resolved flows with postconditions, including imports.
Use `formosa verify main.fz --flow select --timeout 30` for one contracted flow and its dependencies.
Z3 and Go are bundled in the Apple Silicon package. Source builds use `z3` on PATH. `FORMOSA_Z3_PATH` overrides
both. The timeout defaults to ten seconds per solver query. This command needs no model, Go or prior build.

- Put each Boolean `@requires` and `@ensures` on its own line before the body of a pure flow or pure block.
  Requirements constrain inputs. Guarantees can mention inputs and `result` regardless of the output label.
  Locals are out of scope. Reserve `result` as the returned value. Multiple clauses are conjoined.
- In contracts use parentheses, decimal integers, Booleans, unary minus, `*`, `+`, `-`, signed comparisons,
  `==`, `!=`, `not`, `and`, `or` and `implies`. Use `int`, `long` and `bool`. Widths must agree.
  A `const` with a whole number or Boolean works like its literal.
  Flow contracts can also compare values of the same enum with `==` or `!=` and use membership
  such as `role in {Member, Owner}`. Z3 covers only declared variants. Use independent rules for
  allowed and forbidden behavior. A proof covers the stated properties, so keep tests for other
  decisions and for input decoding. Explicit AnTT proofs over enums are unsupported.
  Arithmetic wraps at signed 32 or 64 bits. `x + 1 > x` fails at the maximum integer.
- Flow inputs may also be a single level of scalar struct fields or fixed arrays of 1–256 supported scalars.
  Use literal projections such as `point.x` and `data[0]` in contracts. Executable dynamic indices need a
  proof of bounds on every reachable path. Keep results scalar.
- Write arithmetic in flows with operators. The verifier knows their meaning, so no helper block is assumed.
  It reports `/`, `%` and strings as unsupported. It can also reason about scalar bindings, Boolean logic, conditionals, matches, pure calls and annotated loops or recursion. Effects, assets and
  generated codecs are outside this proof fragment. Keep these in a separate caller.

```fz
flow select(data: [int: 2], i: int) -> value: int
  @requires i >= 0 and i < 2
  @ensures i == 0 implies result == data[0]
  @ensures i == 1 implies result == data[1]
  value = data[i]

  test second slot
    expect select([4, 9], 1) == 9
```

This library flow can be verified directly. Preconditions are proof obligations at calls. They have
no runtime checks. Validate untrusted inputs separately. If verification fails, inspect the named clause and
counterexample. Fix the logic or a missing premise justified by the intended domain. A timeout, unsupported
operation or empty selection establishes nothing.

## Calls and termination

Each reachable block needs a postcondition strong enough for its callers. Ordinary foundation functions
have executable tests but lack formal postconditions. For a proof, use contracted operations with distinct
names and precise guarantees. The verifier checks call requirements, proves contracted flows independently
and can inline uncontracted flows. The following proof depends on the two stated block contracts.

```fz
block atZero(n: int) -> bool
  @ensures result == (n == 0)
  Return true exactly when n is zero.

  test nonzero
    expect not atZero(1)

block previous(n: int) -> int
  @requires n > 0
  @ensures result == n - 1
  Subtract one from the positive input.

  test last step
    expect previous(1) == 0

flow Main(n: int) -> value: int
  @requires n >= 0
  @ensures result == 0
  @invariant i >= 0
  @invariant i <= n
  @decreases i
  value = loop (i = n):
    if atZero(i) then
      yield i
    else
      recur(previous(i))
```

- To prove a loop, assign a final explicit `loop` to the output. Use fresh binding names distinct from
  inputs, output and `result`. Initialize from scalar inputs or literals. Put invariants and one integer
  measure in **flow metadata**. Establish invariants on entry, preserve them and strictly decrease a
  nonnegative measure on each `recur`. Each `yield` must prove the postconditions.
- For direct self-recursion outside `Main`, use `@ensures` and one `@decreases` measure. Establish the
  recursive call's preconditions and a strict decrease to a nonnegative value. For example, with the
  same blocks and contracts, a helper can use `@decreases n` and
  `value = if atZero(n) then 0 else countdown(previous(n))` in a flow named `countdown`.
  Nested loop proofs, combined recursion and loop proofs, and mutual recursion are unsupported.

## Compare against a snapshot

Capture a valid baseline before editing with `formosa snapshot main.fz --output baseline.json`.
Use `formosa impact main.fz --baseline baseline.json --json` from the same project-relative root.
Omit both file options for the per-entry baseline under `.formosa/snapshots/`. Check `complete` first.
For partial results, fix the source diagnostic and repeat the comparison against the same snapshot.

Review individual tests and follow paths to affected callers. Check `definitionChanged` separately from
the local cache decision. A verified build can need fresh evidence while a normal build can reuse code.
Only `--recheck` runs verification. It covers reachable guarantees or all contracted flows in a library.
Use `--timeout` and `--proofs` with that flag. Neither command runs tests, generates code or calls a model.

## Export one policy

Use `formosa export rules.fz --backend go --flow decide --name policy --out service/policy`
with a pure non-Main flow declaring postconditions and no preconditions. Use bool, int, long
or enum ports. Supply pins for reachable blocks outside the standard library. A flow that calls a
standard library block exports but cannot be proven, because those blocks lack postconditions.

An optional `--replace decide=manual.go` selects one hand-written implementation in the same Go
package. Name the function after the callable, prefixed with `formosa_` when that name is
capitalized or reserved in Go. Export runs the selected code and examples, so use trusted inputs
and a dedicated output directory.

Check `formosa report rules.fz --export service/policy --require-proven decide --json`.
The proof gate rejects a replacement even if its examples pass.
Save the complete directory with the report. To restore on a clean machine, use
`formosa export rules.fz --from saved-policy --out service/policy` and repeat the report.
These commands require no model access.

You can also write the scalar IR yourself. `formosa implement main.fz clamp=clamp.ir --verified` proves the contract, runs
the tests and stores the block. A wrong file reports a counterexample. Go stored without `--verified` stays an assumption.

## Interpret the evidence

Run `formosa report main.fz --json` to inspect the program reachable from `Main`. It excludes unused
and test-only dependencies. It reads local evidence without running tests, Go or a model, and leaves
the cache unchanged. Use the same `--timeout` and `--proofs` options as for `verify`.

- In the JSON report, read `callables` and each entry's `status`, `assumptions`, `properties`, `proof`
  and `tests`. Look for the failing property's source and signed counterexample values. Report
  `conditional` guarantees with the assumed blocks. A proof applies only under its preconditions.
- Only matching implementation evidence replayed successfully can discharge a block assumption.
  Explain missing, stale or corrupt evidence. Check `tests.confirmed` before claiming execution.
  Flow tests and ordinary cached implementations have no durable execution evidence.
- A successful report can include `assumed`, `conditional`, `tested`, `trusted` or `unchecked` callables.
  To enforce proofs, add `--require-proven Main` and repeat the option for each other required callable.
  Each must be reachable and `proven`. Any `failed` or `inconclusive` check causes exit code 1.
  Inspect `diagnostics` and `requirements` even when `success` is false.

Report the verified flows and every **assumed block**. Tests and ordinary builds do not prove a
block contract. A normal build also skips flow verification. If an authorized build specifically requires
proven implementations, `formosa crystallize main.fz --verified` generates restricted implementations
for reachable contracted blocks. Each needs scalar inputs and output and at least one postcondition.
The implementation language allows immutable bindings, arithmetic and choices, without calls or loops.
Continue to supply tests. Uncontracted blocks still use ordinary generation.

Run `verify` separately with the same timeout. Matching cached proofs are replayed. A changed block contract,
solver or timeout can leave a block assumed. The proof covers the checked implementation representation.
Go lowering, compilation and execution remain trusted.

For experimental explicit proofs, put `@proof rightIdentity` directly after a flow's
`@ensures result + 0 == x` where its body copies `x`. Supply `rightIdentity = addZero v0` in a text file
and pass `--proofs main.proof` to `verify`. This needs the external pinned AnTT tools configured through
`FORMOSA_ANTT_HOME`. A marked goal needs its named proof. Z3 still handles the other obligations.
