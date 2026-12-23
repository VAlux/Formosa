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
