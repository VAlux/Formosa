# Milestone 10: maintenance study

Formosa's goal is that the thirtieth change to a program takes less work and keeps its guarantees. This milestone tests that
claim and publishes the result, whatever it is.

**Needs** nothing. Prepare it now, before choosing what to improve next. [Back to the roadmap](../../ROADMAP.md)

## The comparison

Apply the same 30 requirement changes to one application written twice: in Formosa and in conventional Go. Use the same agent,
model, requirements and review budget. Give both versions good tools and tests.

- Include changes to rules, data formats and user interface behavior.
- Write all 30 changes **before** starting, so they can't be chosen to suit either version.
- Keep a separate acceptance suite that the agent never sees.
- Freeze the Formosa version for the whole run.

## What to record after each change

| Question | Measure |
| --- | --- |
| Did the change work? | Acceptance failures, regressions and unintended behavior changes |
| How much human work did it take? | Review time, interventions and time spent correcting specifications or code |
| What did automation cost? | Elapsed time, model spend, retries and verification time |
| Can another developer reproduce it? | Clean builds, reuse of stored code and successful proof replay |

Record the initial setup separately from the recurring cost.

## Adoption in a real service

One item is open from the work on policy exports: record how much effort a team needs to adopt one policy in an existing Go
service. The [flight example](../../examples/flight-control-system/verification.md#export-swap-and-restore) shows the steps, but it
was built for that purpose. Measure the time from the first contact to a merged change, and note every place where the team got
stuck.

## Order of work

| Step | Change | Size |
| --- | --- | --- |
| 1 | Choose the application, and write the 30 changes and the hidden acceptance suite | M |
| 2 | Build both starting versions and check them against the suite | M |
| 3 | Run a trial with three changes to test the process | S |
| 4 | Run all 30. Use a configured model only with the maintainer's approval and a spending limit | L |
| 5 | Publish the changes, results and failures | S |

## How the result changes the roadmap

| Result | Next |
| --- | --- |
| Less review and correction in all areas, without more regressions | Expand to larger programs |
| Less work only in business rules | Put [wider proofs](09-wider-proofs.md) and embedding in existing applications ahead of the toolkits |
| No clear benefit | Find out where the time goes before adding features |

**One application and one agent give a first indication, not a general conclusion.** Say so when publishing.

## Decisions to confirm

1. **Which application?** I recommend an extended flight control example. It already has policies, a data format and a user
   interface. The risk is that Formosa was developed with it, so someone else should write the changes.
2. **Before or after milestone 1?** Prepare it now and run it after, because missing type errors would dominate the results.
