package versioning.cas

import lang.verification.{BlockImplementation, ConfiguredVerifier, ContractClause}
import ujson.{Arr, Obj}

/** The scalar implementation language cannot reference other callables or user-defined types. */
final class ProofContext(val verifier: ConfiguredVerifier):
  def evidence(ir: BlockImplementation, definitionHash: String): Obj =
    ProofContext.evidence(ir, definitionHash, verifier.configuration)

object ProofContext:
  private def clauses(values: List[ContractClause]): Arr =
    Arr.from(values.map(_.predicate.canonical).distinct.sorted)

  private[cas] def evidence(ir: BlockImplementation, definitionHash: String, verifierId: String): Obj =
    val block = ir.block
    Obj(
      "format" -> 2,
      "semantics" -> "scalar-bv-v1",
      "implementationLanguage" -> "let-if-v1",
      "verifier" -> verifierId,
      "definition" -> definitionHash,
      "contract" -> Obj(
        "requires" -> clauses(block.contract.requires),
        "ensures" -> clauses(block.contract.ensures)
      ),
      "ir" -> ir.canonical,
      "postconditions" -> "proven",
      "harness" -> "passed"
    )

  /** External Z3 identities contain a local installation path. Keep the timeout and executable fingerprint. */
  def portableId(configuration: String): String =
    configuration.replaceFirst("^(z3:qf-bv-v1:timeout=[0-9]+:)/.*:([0-9a-f]{64})$", "$1external-z3:$2")
