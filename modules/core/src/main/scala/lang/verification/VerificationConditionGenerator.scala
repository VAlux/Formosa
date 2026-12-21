package lang.verification

import lang.*
import lang.model.{BlockKind, FormosaType, OrderedAtom, OrderedStmt, OrderedValue}
import lang.model.FormosaType.{Bool, Int32, Int64}
import lang.model.flow.{Flow, FlowLiteral}
import lang.verification.Predicate.*

import scala.collection.mutable

/** Symbolically execute normalized regions. Discharge preconditions before adding any facts about a call. Each
  * independently verified flow has its own symbolic state, including when reached through another flow.
  */
private[verification] final class VerificationConditionGenerator(
    program: ProgramDef,
    prove: VerificationCondition => Unit,
    satisfiable: VerificationCondition => Boolean,
    abort: DiagnosticReport => Nothing,
    proofs: mutable.Map[String, FlowProof],
    assumed: mutable.Set[String]
):
  private type Bindings = Map[String, Predicate]
  private val blocks = program.blocks.map(b => b.name -> b).toMap
  private val flows = program.flows.map(f => f.name -> f).toMap
  private val ordered = program.orderedFlows.map(f => f.name -> f).toMap

  private def fail(message: String, source: Option[SourceRef]): Nothing =
    abort(DiagnosticReport.one(Diagnostic(DiagnosticDomain.verification, message, source)))

  private def unsupported(name: String, reason: String): Nothing =
    fail(s"Unsupported verification of '$name' ($reason)", program.sources.callable(name))

  private def signature(name: String, inputs: List[Port], output: Port): Unit =
    if inputs.map(_.name).distinct.size != inputs.size then unsupported(name, "duplicate parameters")
    (output :: inputs).foreach { port =>
      if !ContractTypeChecker.supported(port.tpe) then unsupported(name, s"type ${port.tpe} on '${port.name}'")
    }

  private def consistent(name: String, clauses: List[ContractClause], description: String): Unit =
    if clauses.nonEmpty then
      val source = Some(clauses.last.source)
      val query = VerificationCondition(name, description, source, clauses.map(_.predicate), Truth(false))
      if !satisfiable(query) then fail(s"Unsatisfiable $description for '$name'", source)

  private def assume(block: BlockDef): Unit =
    if !assumed.contains(block.name) then
      consistent(block.name, block.contract.requires, "preconditions")
      consistent(block.name, block.contract.clauses, "combined preconditions and postconditions")
      assumed += block.name

  def verifyFlow(flow: Flow, ancestors: Set[String]): Unit =
    if ancestors.contains(flow.name) then unsupported(flow.name, "recursive dependency")
    if !proofs.contains(flow.name) then
      signature(flow.name, flow.inputs, flow.output)
      if flow.effectiveEffects.nonEmpty then unsupported(flow.name, "effectful flow")
      consistent(flow.name, flow.contract.requires, "preconditions")
      val execution = new Execution(flow)
      proofs(flow.name) = execution.run(ancestors)

  private final class Execution(target: Flow):
    private val inputs: Bindings = target.inputs.map(p => p.name -> Ref(p.name, p.tpe)).toMap
    private val obligations = List.newBuilder[String]
    private var facts = target.contract.requires.map(_.predicate)
    private var nextId = 0

    private def fresh(tpe: FormosaType): Predicate =
      nextId += 1
      Ref(s"#$nextId", tpe)

    private def check(clause: ContractClause, bindings: Bindings, description: String, observations: Bindings): Unit =
      val goal = clause.predicate.substitute(bindings)
      prove(VerificationCondition(s"Flow ${target.name}", description, Some(clause.source), facts, goal, observations))
      obligations += description

    def run(ancestors: Set[String]): FlowProof =
      val result = execute(target, inputs, ancestors)
      val bindings = inputs.updated("result", result)
      target.contract.ensures.foreach(clause => check(clause, bindings, clause.expression, bindings))
      FlowProof(target.name, obligations.result())

    private def execute(flow: Flow, args: Bindings, ancestors: Set[String]): Predicate =
      if ancestors.contains(flow.name) then unsupported(flow.name, "recursive dependency")
      val body = ordered.getOrElse(flow.name, unsupported(flow.name, "missing normalized body"))
      val env = statements(body.statements, args, ancestors + flow.name)
      val output = env.getOrElse(flow.output.name, unsupported(flow.name, s"missing output '${flow.output.name}'"))
      expect(output, flow.output.tpe, s"output of '${flow.name}'")

    private def expect(term: Predicate, expected: FormosaType, context: String): Predicate =
      if term.tpe != expected then unsupported(target.name, s"$context requires $expected, found ${term.tpe}")
      term

    private def atom(value: OrderedAtom, env: Bindings): Predicate = value match
      case OrderedAtom.Var(name) => env.getOrElse(name, unsupported(target.name, s"unknown variable '$name'"))
      case OrderedAtom.Literal(FlowLiteral.Int32(n)) => Number(n.toLong, Int32)
      case OrderedAtom.Literal(FlowLiteral.Int64(n)) => Number(n, Int64)
      case OrderedAtom.Literal(FlowLiteral.Bool(b))  => Truth(b)
      case OrderedAtom.Equal(l, r) =>
        val left = atom(l, env)
        val right = atom(r, env)
        // Normalized match compares integer literals at the wider width.
        (left, right) match
          case (Number(n, Int32), _) if right.tpe == Int64 => Binary(Operator.Eq, Number(n, Int64), right)
          case (_, Number(n, Int32)) if left.tpe == Int64  => Binary(Operator.Eq, left, Number(n, Int64))
          case (_, Number(_, Int64)) if left.tpe == Int32  => Truth(false) // out-of-range case literal
          case _ => Binary(Operator.Eq, left, expect(right, left.tpe, "match"))
      case _ => unsupported(target.name, s"only int, long and bool are supported, found $value")

    private def statements(stmts: List[OrderedStmt], initial: Bindings, stack: Set[String]): Bindings =
      stmts.foldLeft(initial) {
        case (env, OrderedStmt.Let(OrderedBinding(name, rhs))) => env.updated(name, value(rhs, env, stack))
        case (env, OrderedStmt.Discard(rhs)) =>
          value(rhs, env, stack)
          env
      }

    private def value(rhs: OrderedValue, env: Bindings, stack: Set[String]): Predicate = rhs match
      case OrderedValue.Atom(a)              => atom(a, env)
      case OrderedValue.Call(id, name, args) => call(id, name, args.map(atom(_, env)), stack)
      case OrderedValue.Condition(cond, yes, no, false) =>
        val test = expect(atom(cond, env), Bool, "if condition")
        val before = facts
        def branch(guard: Predicate, region: OrderedRegion): Option[(Predicate, List[Predicate])] =
          // Evaluate each side against the same prefix. Only new facts cross the join, guarded by this path.
          val path = guard :: before
          val query = VerificationCondition(
            target.name,
            "branch reachability",
            program.sources.flows.get(target.name),
            path,
            Truth(false)
          )
          Option.when(satisfiable(query)) {
            facts = path
            val local = statements(region.statements, env, stack)
            val result = value(region.result, local, stack)
            val added = facts.take(facts.length - path.length)
            result -> added.map(fact => Binary(Operator.Implies, guard, fact))
          }
        val positive = branch(test, yes)
        val negative = branch(Not(test), no)
        facts = positive.toList.flatMap(_._2) ++ negative.toList.flatMap(_._2) ++ before
        (positive, negative) match
          case (Some((a, _)), Some((b, _))) =>
            val result = fresh(a.tpe)
            facts = Binary(Operator.Eq, result, Choose(test, a, expect(b, a.tpe, "if branches"))) :: facts
            result
          case (Some((a, _)), None) => a
          case (None, Some((b, _))) => b
          case _                    => unsupported(target.name, "inconsistent assumptions at conditional")
      case OrderedValue.Condition(_, _, _, true) => unsupported(target.name, "unit match")
      case _                                     => unsupported(target.name, "loops and loop control")

    private def call(id: CallId, name: String, args: List[Predicate], stack: Set[String]): Predicate =
      if stack.contains(name) then unsupported(name, "recursive dependency")
      val (ports, output, contract) = blocks.get(name) match
        case Some(block) =>
          if block.kind != BlockKind.Function then unsupported(name, "asset")
          if block.isEffect || block.effectiveEffects.nonEmpty then unsupported(name, "effectful block")
          if block.contract.ensures.isEmpty then unsupported(name, "block lacks @ensures")
          signature(name, block.inputs, block.output)
          assume(block)
          (block.inputs, block.output, block.contract)
        case None =>
          val flow = flows.getOrElse(name, unsupported(name, "builtin or generated callable"))
          if flow.effectiveEffects.nonEmpty then unsupported(name, "effectful flow")
          signature(name, flow.inputs, flow.output)
          if flow.contract.ensures.nonEmpty then verifyFlow(flow, stack)
          (flow.inputs, flow.output, flow.contract)

      if ports.size != args.size then unsupported(name, s"expected ${ports.size} arguments, got ${args.size}")
      val bindings = ports
        .zip(args)
        .map { (port, arg) =>
          port.name -> expect(arg, port.tpe, s"argument '${port.name}' of '$name'")
        }
        .toMap
      contract.requires.foreach { clause =>
        val arguments = bindings.map((param, value) => s"$name.$param" -> value)
        check(clause, bindings, s"$name precondition ${clause.expression} at ${id.value}", inputs ++ arguments)
      }
      if contract.ensures.isEmpty then execute(flows(name), bindings, stack)
      else
        val result = fresh(output.tpe)
        val all = bindings.updated("result", result)
        facts = contract.ensures.map(_.predicate.substitute(all)) ++ facts
        val source = Some(contract.ensures.last.source)
        val query = VerificationCondition(name, "call consistency", source, facts, Truth(false))
        if !satisfiable(query) then fail(s"Inconsistent postconditions at ${id.value}", source)
        result
