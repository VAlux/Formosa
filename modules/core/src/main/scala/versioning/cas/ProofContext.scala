package versioning.cas

import lang.verification.{BlockImplementation, ConfiguredVerifier, ContractClause}
import ujson.{Arr, Obj}

/** The scalar implementation language cannot reference other callables or user-defined types. */
final class ProofContext(val verifier: ConfiguredVerifier):
  private def clauses(values: List[ContractClause]): Arr =
    Arr.from(values.map(_.predicate.canonical).distinct.sorted)

  def evidence(ir: BlockImplementation, definitionHash: String): Obj =
    val block = ir.block
    Obj(
      "format" -> 2,
      "semantics" -> "scalar-bv-v1",
      "implementationLanguage" -> "let-if-v1",
      "verifier" -> verifier.configuration,
      "definition" -> definitionHash,
      "contract" -> Obj(
        "requires" -> clauses(block.contract.requires),
        "ensures" -> clauses(block.contract.ensures)
      ),
      "ir" -> ir.canonical,
      "postconditions" -> "proven",
      "harness" -> "passed"
    )
