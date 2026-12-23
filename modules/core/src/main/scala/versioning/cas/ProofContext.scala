package versioning.cas

import lang.{Port, ProgramDef}
import lang.verification.{BlockImplementation, ConfiguredVerifier, Contract, ContractClause}
import ujson.{Arr, Obj}

/** A proof has its own identity. Neither source positions nor the model's formatting participate. */
final class ProofContext(program: ProgramDef, val verifier: ConfiguredVerifier):
  private def clauses(values: List[ContractClause]): Arr =
    Arr.from(values.map(_.predicate.canonical).distinct.sorted)

  private def signature(name: String, inputs: List[Port], output: Port, contract: Contract): Obj =
    val result = Obj(
      "name" -> name,
      "inputs" -> Arr.from(inputs.map(p => Arr(p.name, p.tpe.render))),
      "result" -> output.tpe.render,
      "requires" -> clauses(contract.requires),
      "ensures" -> clauses(contract.ensures)
    )
    if contract.invariants.nonEmpty then result("invariants") = clauses(contract.invariants)
    contract.decreases.foreach(c => result("decreases") = c.predicate.canonical)
    result

  // The initial IR is call-free. Conservatively bind evidence to the resolved contract environment,
  // including imported declarations, until individual IR calls can identify a smaller dependency set.
  private lazy val contracts =
    val blocks = program.blocks.filter(_.contract.clauses.nonEmpty).map { b =>
      b.name -> signature(b.name, b.inputs, b.output, b.contract)
    }
    val flows = program.flows.filter(_.contract.clauses.nonEmpty).map { f =>
      f.name -> signature(f.name, f.inputs, f.output, f.contract)
    }
    (blocks ++ flows).sortBy(_._1)

  def evidence(ir: BlockImplementation, definitionHash: String): Obj =
    val block = ir.block
    val record = Obj(
      "semantics" -> "scalar-bv-v1",
      "implementationLanguage" -> "let-if-v1",
      "verifier" -> verifier.configuration,
      "definition" -> definitionHash,
      "contract" -> signature(block.name, block.inputs, block.output, block.contract),
      "dependencies" -> Arr.from(contracts.collect { case (name, value) if name != block.name => value }),
      "ir" -> ir.canonical,
      "postconditions" -> "proven",
      "harness" -> "passed"
    )
    if program.enums.nonEmpty then
      record("enums") = Arr.from(program.enums.sortBy(_.id).map(e => Arr(e.id, Arr.from(e.variants))))
    record
