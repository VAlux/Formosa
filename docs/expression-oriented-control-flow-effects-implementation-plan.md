# Formosa Implementation Plan: Expression-Oriented Control Flow, State, and Effects

Status: draft execution plan

Last updated: 2026-04-06

Related documents:

- [Expression-Oriented Control Flow, State, and Effect Capabilities Spec](./expression-oriented-control-flow-effects-spec.md)

## Purpose

This document turns the design spec into an implementation plan with concrete phases, dependencies, deliverables, and acceptance criteria.

The plan is intentionally staged so Formosa can evolve from the current DAG-based flow model to a structured expression-oriented language without requiring a full rewrite in a single step.

## Guiding Strategy

The implementation should follow four rules:

1. Replace foundations before adding syntax sugar.
2. Preserve backward compatibility for the existing flat flow subset wherever practical.
3. Land correctness-enabling changes before user-facing host/runtime features.
4. Keep each phase independently testable.

This implies the following order:

1. New structured flow model.
2. Ordered expression parsing and lowering.
3. Control flow and loops.
4. Effect capability checking.
5. Builtins and provider backends.
6. Ergonomics and higher-level language features.

## Phase Overview

| Phase | Name | Primary Outcome |
|---|---|---|
| 0 | Groundwork | establish docs, naming, invariants, and migration strategy |
| 1 | Structured Flow Core | replace wire-only flow representation with structured flow AST/IR |
| 2 | Ordered Expressions | add literals, expression parsing, ANF-style lowering, and deterministic evaluation order |
| 3 | Branching and Loops | add expression-oriented `if`, `do`, `loop`, and loop-carried state |
| 4 | Effect Capability System | infer and validate effects in types and flows |
| 5 | Builtins and Providers | add runtime-backed builtins and target-selected provider implementations |
| 6 | Runtime-Driven Programs | allow long-running and interactive `Main` flows using loops and builtins |
| 7 | Ergonomics and Hardening | sugar, diagnostics, migration tooling, and broader examples/tests |

## Phase 0: Groundwork

### Intent

Create stable implementation boundaries before touching the compiler core.

### Deliverables

- design spec committed
- implementation plan committed
- tracking board committed
- agreed naming for new AST/IR layers
- agreed compatibility policy for old flow syntax

### Tasks

- define the names of the new core syntax and IR types
- decide whether flow normalization happens in `Parser.scala` or in a later lowering pass
- decide whether provider metadata lives in markdown, YAML, or both
- decide how to represent builtin declarations in the program model

### Acceptance Criteria

- implementation tasks are visible in `BOARD.md`
- there is a single documented source of truth for the new language model

## Phase 1: Structured Flow Core

### Intent

Replace the current wire-graph-centric flow representation with a structured model that can support control flow and call-site identity.

### Why this phase comes first

The current model cannot correctly represent:

- repeated calls to the same callee
- ordered effects
- structured branching
- loops

Until this changes, every higher-level feature would be implemented against the wrong abstraction.

### Deliverables

- new structured flow AST in the program model
- unique call-site identifiers in the AST or normalized IR
- compatibility layer for existing flat assignment flows
- parse output and debug output updated to display the new structure

### Suggested changes

- replace or supplement `Flow(name, inputs, output, wires)` with a body-based representation
- introduce expression nodes for:
  - variables
  - literals
  - calls
  - field access
  - struct literals
- introduce ordered region or body nodes for flow bodies
- preserve current top-level `Flow:` sections, but parse them into a body instead of directly into wires

### Compatibility strategy

During the transition:

- `flowSources` is the source-facing structured AST
- `flows` remains the normalized wire-based compatibility IR for the existing linker
- parser output should default to showing structured flows
- normalized wire flows should remain available for debugging until the linker is rewritten around the structured IR

This is the intended Phase 1 bridge. It lets the repository gain the new language foundation without forcing codegen and runtime changes in the same patch series.

### Dependencies

- Phase 0 complete

### Risks

- trying to preserve wire-based APIs too long and ending up with a split architecture
- conflating source AST with normalized IR too early

### Acceptance Criteria

- repeated calls to the same callee are distinguishable in the internal model
- current simple flows still parse and compile
- no compiler stage depends on callee-name-as-call-site identity

## Phase 2: Ordered Expressions

### Intent

Add a real expression language for flows and lower it into an explicitly ordered form.

### Deliverables

- parsing for literals in flow expressions
- parsing for nested call arguments
- parsing for field access and struct literals
- an ordered normalized IR, preferably ANF or equivalent
- deterministic evaluation order for effectful and pure expressions

### Suggested changes

- extend flow argument parsing beyond identifiers
- add an expression parser with precedence rules
- normalize expressions so code generation and effect inference operate over a small, explicit core
- ensure every call expression receives a stable call-site id during or after normalization

### Dependencies

- Phase 1 complete

### Risks

- trying to lower directly from source syntax to C without normalization
- mixing evaluation order semantics with optimization too early

### Acceptance Criteria

- flows can call functions with literal and nested expression arguments
- the execution order of effectful subexpressions is deterministic and testable
- the linker no longer needs topological sorting as the semantic execution model

## Phase 3: Branching and Loops

### Intent

Introduce expression-oriented structured control flow.

### Deliverables

- `if` expressions
- `do` region expressions
- `loop` expressions with loop-carried bindings
- `yield` and `recur` semantics
- type checking for loop carries and branch consistency
- C lowering for structured control flow

### Suggested implementation order

1. `do`
2. `if`
3. `loop`

This order is useful because:

- `do` provides ordered region semantics
- `if` depends on expression-valued regions
- `loop` depends on both regions and well-defined expression typing

### Dependencies

- Phase 2 complete

### Risks

- adding mutable syntax before semantic loop-carried state exists
- lowering loops directly from surface syntax without a loop core construct

### Acceptance Criteria

- users can write value-producing conditional logic in flows
- users can write iterative flows without graph cycles
- code generation emits structured C for branches and loops
- current one-shot CLI programs still work

## Phase 4: Effect Capability System

### Intent

Make effects visible in the type system and validated by the compiler.

### Deliverables

- effect set representation in callable and flow types
- `@effects` parsing for blocks, flows, and builtins
- inferred effects for flow expressions
- validation of explicit `@effects` declarations
- effect information surfaced in diagnostics and parse/debug output

### Suggested scope for first implementation

- effect sets are concrete capability names
- declarations are treated as upper bounds
- compiler warns on over-declaration
- no full effect polymorphism yet

### Dependencies

- Phase 2 complete
- Phase 3 preferred but not strictly required for the first inference pass

### Risks

- making the first effect system too ambitious
- trying to land effect polymorphism before the concrete capability model is stable

### Acceptance Criteria

- pure and effectful callables are distinguishable by type
- flows infer effect sets from their bodies
- explicit declarations are checked
- missing or incompatible effects produce actionable errors

## Phase 5: Builtins and Providers

### Intent

Move platform-dependent host integration into runtime-backed builtins selected by target providers.

### Deliverables

- program model support for builtin declarations
- provider manifest format
- target/provider selection mechanism
- linker support for runtime provider sources or objects
- first provider families:
  - terminal
  - time
  - random

### Suggested first builtin surface

- `sleepMs`
- `nowMs`
- `readKey`
- `enterRawMode`
- `restoreTerminal`

### Suggested first concrete backend

- POSIX provider using `termios`, `select` or `pselect`, and standard libc time facilities

### Dependencies

- Phase 4 complete for capability checking
- Phase 3 complete for loops and long-running flows

### Risks

- allowing runtime-backed host operations to bypass capability checking
- baking provider semantics into the language instead of into the target/runtime layer

### Acceptance Criteria

- a builtin can be declared in source and resolved through a provider manifest
- target selection controls which provider implementation is linked
- missing providers are caught before final link

## Phase 6: Runtime-Driven Programs

### Intent

Allow `Main` flows to become long-running and interactive without changing the language model again.

### Deliverables

- generated `main()` can host long-running loops
- CLI-style one-shot `Main` remains supported
- runtime-backed interactive flows can compile into a single static binary
- output policy for long-running programs is explicitly defined

### Suggested changes

- separate `Main` flow result printing from the current hard-coded "print result and exit" assumption
- only auto-print return values for CLI-style pure programs, or make printing explicit for all programs
- ensure long-running flows can own their event loop cleanly

### Dependencies

- Phase 3 complete
- Phase 5 complete

### Risks

- keeping implicit print-and-exit semantics for programs that are now effect-driven
- coupling interactive program support too tightly to terminal use cases

### Acceptance Criteria

- `Main` can legally be an infinite or conditionally terminating loop
- interactive or service-like flows compile and run without compiler hacks

## Phase 7: Ergonomics and Hardening

### Intent

Improve usability after the semantic core is stable.

### Candidate deliverables

- optional mutable-looking sugar lowering to loop-carried state
- exact-match effect mode
- flow-level examples/tests
- better parse and type errors
- struct update syntax
- sum types and `match`
- standard library examples exercising the new language model

Implemented in the current repository state:

- `var`, `:=`, and `while ...:` surface sugar lower to the loop core
- `@effects!` enables exact effect declaration checking
- example programs cover mutable sugar and runtime-backed builtins

### Dependencies

- Phases 1 through 6 substantially complete

### Risks

- shipping too much sugar before the core semantics are battle-tested

### Acceptance Criteria

- the language feels materially easier to use without changing the semantic core
- new examples cover branching, state machines, and runtime-backed programs

## Detailed Work Breakdown

This section lists the most important concrete work items by subsystem.

### Parser

- replace identifier-only arg parsing with full expression parsing
- add metadata parsing for `@effects`, `@provider`, and future directives
- support indentation-sensitive multiline expressions
- preserve old flat flow syntax

### Program Model

- introduce new expression and region nodes
- represent effect sets on callables and flows
- represent builtins distinctly from LLM-generated blocks
- remove or isolate wire-only assumptions

### Type Checker

- implement expression typing
- implement branch type checking
- implement loop carry validation
- infer flow effects
- validate explicit effect annotations

### Lowering

- normalize source AST into ordered IR
- assign unique call-site identifiers
- preserve source order of effectful evaluation

### Linker/Codegen

- replace topological ordering as the main flow execution strategy
- emit structured C blocks for regions, branches, and loops
- link provider runtime sources or objects
- define final `main()` printing behavior

### Runtime

- add provider interface
- add provider manifests
- add POSIX implementations for terminal/time/random
- add tests for host-integration primitives

### Docs and Examples

- update language docs and examples
- add new examples for `if`, `do`, `loop`, and builtins
- document effect capabilities and provider selection

## Recommended Landing Sequence

The following is the recommended merge order for implementation work:

1. docs and tracking files
2. new flow AST alongside the old model
3. parser support for simple expression nodes
4. normalization pass
5. linker/codegen switched to structured flow execution
6. `if` and `do`
7. `loop`
8. effect capability inference and checking
9. builtin and provider model
10. POSIX runtime provider
11. runtime-driven examples
12. syntax sugar and additional language features

This order minimizes risk because it lands foundational correctness work before platform integration.

## Definition of Done

This initiative is complete when all of the following are true:

- the wire-only DAG model is no longer the semantic foundation of flows
- flows are expression-oriented and support structured branching and looping
- effects are represented and validated in types
- builtins and providers cleanly separate language semantics from platform runtime
- Formosa can compile both one-shot CLI programs and long-running runtime-driven programs into a single static binary
- the repository has tests and examples covering the new model

## Immediate Recommendation

Start Phase 1 first and keep it narrow:

- new flow AST
- call-site identity
- ordered bodies
- backward-compatible parsing for the old flat flow subset

Do not begin with terminal builtins or mutable syntax. Those are downstream of the core architectural change.
