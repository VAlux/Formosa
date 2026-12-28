package lang.verification

import lang.{Port, SourceRef}
import lang.model.FormosaType
import lang.model.FormosaType.{Bool, Int32, Int64}
import lang.model.flow.{Flow, FlowExpr, FlowLiteral, FlowStmt}
import lang.model.flow.Flow.{FlowBinding, StructDef}
import lang.parser.RawClause
import lang.verification.ContractTypeChecker.Error

import scala.collection.mutable.ListBuffer

/** Resolve projections after imports have supplied all struct definitions. Only scalar leaves reach a solver. */
private[lang] object FlowContracts:
  val maxArraySize = 256

  def fields(port: Port, structs: Map[String, StructDef]): List[Port] = port.tpe match
    case FormosaType.Array(element, size) if size > 0 && size <= maxArraySize =>
      List.tabulate(size)(i => Port(s"${port.name}[$i]", element))
    case FormosaType.Named(name) if structs.contains(name) =>
      structs(name).fields.map(f => Port(s"${port.name}.${f.name}", f.tpe))
    case _ => List(port)

  def check(
      flow: Flow,
      raw: List[RawClause],
      structs: Map[String, StructDef],
      domains: Map[String, FormosaType.Finite],
      outputLabel: Option[String],
      constants: Map[String, FlowLiteral] = Map.empty
  ): Contract =
    if raw.isEmpty then return Contract()
    if flow.inputs.exists(_.name == "result") then
      throw Error("Contracted inputs cannot be named 'result'", raw.head.source)
    if flow.inputs.map(_.name).distinct.size != flow.inputs.size then
      throw Error("Contracted inputs must have distinct names", raw.head.source)
    val visible = constants -- flow.inputs.map(_.name) -- outputLabel
    val inputs = flow.inputs.flatMap(fields(_, structs))
    val requires = ListBuffer.empty[ContractClause]
    val ensures = ListBuffer.empty[ContractClause]
    val invariants = ListBuffer.empty[ContractClause]
    var decreases = Option.empty[ContractClause]
    val loop = flow.statements.lastOption.collect {
      case FlowStmt.Let(FlowBinding(name, value: FlowExpr.Loop, _)) if name == flow.output.name => value
    }
    lazy val scope = inputs ++ loop.toList.flatMap(l => carried(flow, l, raw.head.source))
    var previous = ""
    raw.foreach { case RawClause(directive, text, source) =>
      directive match
        case "requires" => requires += ContractTypeChecker.check(text, source, inputs, None, domains, constants = visible)
        case "ensures" =>
          val output = Some(flow.output.tpe)
          ensures += ContractTypeChecker.check(text, source, inputs, output, domains, outputLabel, visible)
        case "proof" =>
          if (flow.output :: inputs).exists(_.tpe.isInstanceOf[FormosaType.Finite]) then
            throw Error("Explicit AnTT proofs do not support enums", source)
          if previous != "ensures" || !text.matches("[A-Za-z][A-Za-z0-9_]*") then
            throw Error("Expected @proof NAME directly after @ensures", source)
          val clause = ensures.last
          ensures(ensures.size - 1) = clause.copy(proof = Some(ProofRequest(text, source)))
        case "invariant" =>
          if loop.isEmpty then throw Error("@invariant requires a final loop producing the flow output", source)
          invariants += ContractTypeChecker.check(text, source, scope, None, domains, constants = visible)
        case "decreases" =>
          if decreases.nonEmpty then throw Error("Duplicate @decreases", source)
          val env = scope.map(p => p.name -> p.tpe).toMap
          val term = ContractTypeChecker.expression(
            text,
            source,
            env,
            Int32,
            allowConditional = false,
            measure = true,
            constants = visible
          )
          decreases = Some(ContractClause(term, source))
        case other => throw Error(s"Unknown directive @$other", source)
      previous = directive
    }
    if invariants.nonEmpty && decreases.isEmpty then
      throw Error("A loop invariant requires @decreases", invariants.head.source)
    decreases.foreach { measure =>
      if ensures.isEmpty then throw Error("@decreases requires @ensures", measure.source)
      if loop.isDefined && invariants.isEmpty then throw Error("A loop measure requires @invariant", measure.source)
      if loop.isEmpty && !flow.statements.exists(lang.parser.Parser.collectStmtCallees(_).contains(flow.name)) then
        throw Error("@decreases requires a recursive call or a final loop", measure.source)
    }
    Contract(requires.toList, ensures.toList, invariants.toList, decreases)

  private def carried(flow: Flow, loop: FlowExpr.Loop, source: SourceRef): List[Port] =
    val names = loop.bindings.map(_.name)
    val reserved = flow.inputs.map(_.name).toSet ++ Set(flow.output.name, "result")
    if names.distinct.size != names.size || names.exists(reserved) then
      throw Error("Loop proof bindings must be distinct from inputs, result and the output", source)
    loop.bindings.map { binding =>
      val tpe = binding.initialValue match
        case FlowExpr.Literal(FlowLiteral.Int32(_)) => Int32
        case FlowExpr.Literal(FlowLiteral.Int64(_)) => Int64
        case FlowExpr.Literal(FlowLiteral.Bool(_))  => Bool
        case FlowExpr.Literal(FlowLiteral.Variant(domain, _)) => domain
        case FlowExpr.Var(name) if flow.inputs.exists(_.name == name) => flow.inputs.find(_.name == name).get.tpe
        case _ => throw Error("Initialize loop proof bindings from scalar inputs or literals", source)
      if !ContractTypeChecker.supported(tpe) then throw Error("Loop proof bindings must be scalar", source)
      Port(binding.name, tpe)
    }
