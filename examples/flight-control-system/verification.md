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

## What changes break the checks?

| Edit to the policy | First check that catches it |
| --- | --- |
| Add Boarding to the enum alone | Parsing identifies the missing case |
| Permit Cancelled to Departed | The first terminal-state clause fails with that pair |
| Permit Landed to Scheduled | The second terminal-state clause fails |
| Remove Scheduled to Delayed | The positive requirement fails |
| Permit Delayed to Delayed | The prohibition on self-transitions fails |
| Permit Delayed to InAir | All four clauses hold, but the matrix test fails |

## Initial maintenance measurements

The baseline is revision `9893eaa`. Count nonblank lines from the old block signature through
its last assertion and from the new enum declaration through the policy's last assertion.

| Measure | Original block | Typed flow |
| --- | ---: | ---: |
| Policy, declaration, and inline examples | 32 lines | 24 lines |
| Independently proven requirements | 0 | 4 |
| Generated implementations required for the decision | 1 | 0 |
| Explicit inline example assertions | 13 | 2 |

The new 24 lines include 20 lines for the domain, contracts and table. The explicit decoder
adds 12 more nonblank lines in the API, including its result type, before tests. Neither count
includes the separate Scala matrix, boundary tests or the cost of implementing language support.

A local focused check took a median of 0.90 seconds across three fresh JVM processes, including
startup and Z3, excluding SBT and compilation. All three succeeded with zero block assumptions and
zero model calls. A one-line edit to the Cancelled row produced a named counterexample in the
same command. A one-line addition of Boarding produced a missing-case diagnostic before solving.

These observations cover one policy. They do not estimate review time or savings over a sequence
of application changes. A new external status also needs a wire mapping, configuration and UI work.

## Preview changes

The [impact CLI suite](../../modules/cli/src/test/scala/entrypoint/ImpactCliSuite.scala) makes temporary
copies of this application, seeds two synthetic local pins and saves a baseline. Run the suite from
the repository root with Z3 and Go available. Set the measurement flag to print the elapsed time
and counts for each preview.

```sh
FORMOSA_MEASURE_IMPACT=1 sbt "cli/testOnly entrypoint.ImpactCliSuite"
```

To explore the first two edits interactively, start in a scratch copy of the example and keep the
same snapshot throughout.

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
   properties. The suite then runs an independent 49-pair matrix and API tests through the Go backend.
4. **Introduce a regression.** In a separate copy, snapshot `domain.fz`, allow Cancelled to enter
   Departed, and run `formosa impact domain.fz --recheck`. The library report names the offending
   pair and exits with status 1.

### Local measurements

Each row is one in-process CLI invocation, including JSON rendering and excluding SBT startup,
snapshot capture and execution of the separate Go tests. The recheck column includes the preview.
Times vary with JVM warmup and machine load. Test counts include edited tests.

| Edit | Changes | Other declarations to review | Tests | Preview | With recheck |
| --- | ---: | ---: | ---: | ---: | ---: |
| Boarding alone | 1 | 7 | 6 | — | 67 ms, blocked |
| Header text | 1 | 4 | 0 | 52 ms | — |
| Complete Boarding | 10 | 11 | 6 | 35 ms | 484 ms |
| Cancelled may depart, library | 1 | 0 | 2 | — | 352 ms, failed |

Both valid application edits preserved the two fixture pins for `filterFlightsJson` and `printBanner`
and reused three bundled blocks. Neither edit caused a conservative generation miss. The fixture
pins only exercise cache selection. No generated application code was executed from them.
The previews made zero provider calls. A fresh checkout without local pins will show missing
implementations independently of whether their definitions changed.
