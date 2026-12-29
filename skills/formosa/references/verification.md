# Contracts and verification

## Decide what to prove

Run `formosa verify main.fz` to check all resolved flows with postconditions, including imports.
Use `formosa verify main.fz --flow select --timeout 30` for one contracted flow and its dependencies.
Z3 and Go are bundled in the Apple Silicon package. Source builds use `z3` on PATH. `FORMOSA_Z3_PATH` overrides
both. The timeout defaults to ten seconds per solver query. This command needs no model, Go or prior build.

- Put each Boolean `@requires` and `@ensures` on its own line before the body of a pure flow.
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
- Write arithmetic in flows with operators. The verifier knows their meaning.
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

The verifier checks call requirements, proves contracted flows independently and can inline uncontracted flows.

```fz
flow atZero(n: int) -> yes: bool
  @ensures result == (n == 0)
  yes = n == 0

  test nonzero
    expect not atZero(1)

flow previous(n: int) -> value: int
  @requires n > 0
  @ensures result == n - 1
  value = n - 1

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
  same flows and contracts, a helper can use `@decreases n` and
  `value = if atZero(n) then 0 else countdown(previous(n))` in a flow named `countdown`.
  Nested loop proofs, combined recursion and loop proofs, and mutual recursion are unsupported.

## Compare against a snapshot

Capture a valid baseline before editing with `formosa snapshot main.fz --output baseline.json`.
Use `formosa impact main.fz --baseline baseline.json --json` from the same project-relative root.
Omit both file options for the per-entry baseline under `.formosa/snapshots/`. Check `complete` first.
For partial results, fix the source diagnostic and repeat the comparison against the same snapshot.

Follow paths to affected callers and tests.
Only `--recheck` runs verification. It covers reachable guarantees or all contracted flows in a library.
Use `--timeout` and `--proofs` with that flag. Neither command runs tests, generates code or calls a model.

## Export one policy

Use `formosa export rules.fz --backend go --flow decide --name policy --out service/policy`
with a pure non-Main flow declaring postconditions and no preconditions. Use bool, int, long
or enum ports.

An optional `--replace decide=manual.go` selects one hand-written implementation in the same Go
package. Name the function after the callable, prefixed with `formosa_` when that name is
capitalized or reserved in Go. Export runs the selected code and examples, so use trusted inputs
and a dedicated output directory.

Check `formosa report rules.fz --export service/policy --require-proven decide --json`.
The proof gate rejects a replacement even if its examples pass.
Save the complete directory with the report. To restore on a clean machine, use
`formosa export rules.fz --from saved-policy --out service/policy` and repeat the report.

## Interpret the evidence

Check each required flow with `--require-proven NAME`. Exported replacements remain assumptions.
A passing test is evidence for that example. Report proven obligations separately from test outcomes.
Run verification explicitly. Ordinary builds skip proofs.
