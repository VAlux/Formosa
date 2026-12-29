# Checking the flight lifecycle

The service decodes two externally configured strings in [api.fz](api.fz). When both are valid,
it calls the pure transition table in [domain.fz](domain.fz). The policy has no preconditions and
depends on no generated code. Z3 checks its four guarantees for every pair of declared statuses.

## Reproduce the checks

Run from the repository root with Z3 and the Go SDK available.

```sh
formosa verify examples/flight-control-system/domain.fz --flow canTransition
formosa report examples/flight-control-system/main.fz --require-proven canTransition
formosa test examples/flight-control-system/api.fz
sbt "backendGo/testOnly TestRunnerSuite" "verifierSmt/testOnly verification.smt.FlowVerificationSuite"
```

The report requires proof of the reachable policy. It leaves string parsing, HTTP, Go lowering
and runtime behavior outside that proof. The API tests check the configured strings, routing,
valid and denied moves, unknown values and malformed JSON. The backend suite separately executes
all 36 decisions against a fixed regression matrix with seven allowed moves. The matrix is test
data and never contributes to a proof or the deployed application.

## Export, swap and restore

Start in a scratch copy of this directory with Formosa, Go and Z3 available. The
[Go consumer](go-service/consumer_test.go) imports `formosa_generated/policy` from its own
module. It checks all 36 status pairs and rejects out-of-range enum values.

```sh
formosa export domain.fz --backend go --flow canTransition --name policy --out go-service/policy
(cd go-service && go test -count=1 ./...)
formosa report domain.fz --export go-service/policy --require-proven canTransition
cp -R go-service/policy saved-policy
```

Formosa exports the typed transition flow. The JSON filtering flow and HTTP service stay in the application. Only the two named examples are part of the export receipt. The Go matrix runs separately.

Switch to the [hand-written function](manual/transition.go) and keep the same caller.

```sh
formosa export domain.fz --backend go --flow canTransition --name policy --out go-service/policy \
  --replace canTransition=manual/transition.go
(cd go-service && go test -count=1 ./...)
formosa report domain.fz --export go-service/policy --require-proven canTransition --json
```

The last command should exit **1**. Check `export.replaced`, `callables[0].status` and
`callables[0].tests.confirmed`. The status is `assumed` even though both examples and the
matrix pass. A plain source verification would still check the original transition table.

Copy the saved directory and the Formosa sources with their imports to a clean workspace, or
restore over the replacement in the same checkout.

```sh
formosa export domain.fz --from saved-policy --out go-service/policy
(cd go-service && go test -count=1 ./...)
formosa report domain.fz --export go-service/policy --require-proven canTransition
```

The original release digest returns. Z3 rechecks the four clauses and the gate passes. Save the
report and the entire export directory with the service build. The digest can detect changed
files but cannot authenticate the person or build that produced them.

## What changes break the checks?

| Edit to the policy | First check that catches it |
| --- | --- |
| Add Boarding to the enum alone | Parsing identifies the missing case |
| Permit Cancelled to Departed | The first terminal-state clause fails with that pair |
| Permit Landed to Scheduled | The second terminal-state clause fails |
| Remove Scheduled to Delayed | The positive requirement fails |
| Permit Delayed to Delayed | The prohibition on self-transitions fails |
| Permit Delayed to InAir | All four clauses hold, but the matrix test fails |

## Preview changes

To explore the first two edits, start in a scratch copy of the example and keep the same snapshot throughout.

```sh
formosa snapshot main.fz
# Add Boarding below Delayed in FlightStatus.
formosa impact main.fz
# Restore domain.fz, then change Operations Desk to Dispatch Desk in appHeader.
formosa impact main.fz --json
```

1. **Add the enum variant alone.** The parser identifies the missing match case. The saved graph
   links the new domain to the policy, `DecodedStatus`, the decoder, the API and six named tests.
   The input domain grows from 36 to 49 pairs. The preview withholds build predictions until the
   source is valid.
2. **Change only the header.** The linker's static reference from `renderIndexBody` includes the
   edited `appHeader`. Both the policy and the UI feed `responseBody`, `responseForRequest` and
   `Main`. This explains the shared callers. The header has no path to the policy proof.
3. **Complete Boarding.** Keep the existing seven moves. Allow Scheduled and Delayed to enter
   Boarding, and Boarding to enter Departed or Cancelled. Add the configured wire value, decoder
   branch, API assertions, filter option and JavaScript list. Change the old invalid status example
   from BOARDING to UNKNOWN. The strings in the UI and JSON need human review because Formosa cannot
   infer their relationship to the enum. Run `formosa impact main.fz --recheck` to confirm all four
   properties. Extend the independent matrix to all 49 pairs and rerun the API tests.
4. **Introduce a regression.** In a separate copy, snapshot `domain.fz`, allow Cancelled to enter
   Departed, and run `formosa impact domain.fz --recheck`. The library report names the offending
   pair and exits with status 1.
