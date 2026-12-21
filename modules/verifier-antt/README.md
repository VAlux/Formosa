# Experimental explicit proofs

Formosa uses [AnTT](https://github.com/anthropics/rattle/tree/3237c1496bb7566637d2bacf51c67d8c984d4e56/antt) to check proof terms against typed verification conditions. This backend is opt-in. Automatic verification and verified block generation continue to use Z3.

## Run an example

From the repository root, install rustup with stable Rust and a C compiler, then run

```sh
./scripts/prepare-antt.sh
export FORMOSA_ANTT_HOME="$PWD/target/antt"
sbt "run verify examples/verified-explicit.fz --proofs examples/verified-explicit.proof"
```

The [setup script](../../scripts/prepare-antt.sh) downloads the archive for the [pinned revision](src/main/resources/antt/revision.txt), checks its SHA-256, builds the two executables with the Cargo lockfile and overflow checks enabled, and records both executable digests. To reuse a downloaded source archive, set `FORMOSA_ANTT_ARCHIVE` to its absolute path. Cargo also needs its dependency cache for offline builds. Pass an installation directory to the script to keep the tools outside `target/` across clean builds.

Point `FORMOSA_ANTT_HOME` at a trusted installation. The local manifest detects accidental drift. Whoever can replace both executables and the manifest controls the verifier. Formosa does not search the working directory or download tools during verification.

## Write a proof

Give a flow postcondition a proof name. The same name may appear at multiple sites. Each site receives a separate check.

```fz
flow copy(x: long) -> value: long
  @ensures result + 0 == x
  @proof rightIdentity

  value = x
```

The artifact is a UTF-8 text file. Each nonempty line supplies one named proof body or starts with `//` for a comment. For the flow above, write

```text
rightIdentity = addZero v0
```

Formosa substitutes the actual flow result into the goal and binds symbolic values in order of first occurrence, visiting the goal before the facts. Here `v0` stands for `x`. The proof applies the [addZero lemma](src/main/resources/antt/Formosa/Contracts.antt) by structural induction on the bits of a word. Reusing this proof for a different contract requires it to type-check against that new goal.

| Term | Meaning |
| --- | --- |
| `v0`, `v1`, … | Universally quantified symbols in the generated statement |
| `h0`, `h1`, … | Evidence of assumptions in verification-condition order, including path and call facts |
| `done` | Witness for a Boolean expression that computes to true |
| `sameBit v0`, `sameWord v0` | Reflexivity of the corresponding equality test |
| `addZero v0` | Adding zero on the right preserves the word |
| `doubleInvert v0` | A Boolean agrees with its double negation |
| `identityProof (sameBit v0)` | Parenthesized application of a checked term |
| `on`, `off` | The Boolean values true and false |

Names must begin with an ASCII letter, followed by ASCII letters, digits or underscores. Bodies are limited to applications of these names and terms. There is no support for holes, module imports, axioms, arbitrary declarations or replacing the statement. This applies equally to hand-written and model-authored bodies. Verification itself never requests a model. The file limit is 64 KiB, with up to 256 tokens and 32 nested parentheses per term.

## What the checker establishes

The Scala encoder maps pure typed predicates to fixed-width little-endian words and Boolean operations. The [library](src/main/resources/antt/Formosa) defines signed comparison, wrapping operations, conditional evaluation, hypotheses, finite indices and induction over iteration counts. Core is responsible for symbolic execution, index safety, the induction rule for recursive calls and loop invariant obligations. Z3 checks the automatic premises. AnTT checks only marked postconditions under the generated hypotheses. Any assumed blocks in the report remain assumptions.

The checker creates a fresh project for each obligation and disables the upstream cache. It checks all declarations without holes, exports core terms module by module, then asks `antt-core` to recheck the exact named theorem. A single timeout covers these processes. Formosa requires a successful exit, the statement hash, no axioms or native answers, and a final passing verdict. It discards the temporary project and writes no proof results to the block cache.

**Experimental status.** [Upstream](https://github.com/anthropics/rattle/blob/3237c1496bb7566637d2bacf51c67d8c984d4e56/antt/README.md) describes an unmaintained research preview. The [core checker](https://github.com/anthropics/rattle/blob/3237c1496bb7566637d2bacf51c67d8c984d4e56/antt/docs/core-checker.md) supports the additional proved kernel only on Linux. Formosa requests both kernels on Linux. On Apple Silicon, the external tools build and recheck exported terms with the main kernel. This second pass uses the same kernel. The upstream cache relies on Linux's `/proc`, which is why the portable path uses fresh exports.

The trusted base includes Formosa's semantics, translation and induction rules, the checked library definitions, the external elaborator and kernels, serialization, Rust dependencies and the local toolchain. Upstream's kernel proof covers a subset of those components. This integration establishes no machine-code, resource-bound or whole-toolchain soundness guarantee.

Run `sbt verifierAntt/test 'cli/testOnly *VerificationCliSuite'` with both solvers configured for real integration tests. The manual [formal verification workflow](../../.github/workflows/verification.yml) also exercises Linux kernel selection.
