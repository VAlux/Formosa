package lang.verification

import lang.*
import lang.model.{BlockKind, FormosaType, OrderedAtom, OrderedBlock, OrderedStmt, OrderedValue}
import lang.model.FormosaType.{Bool, Int32, Int64}
import lang.model.flow.{Flow, FlowExpr, FlowLiteral, FlowOperator, FlowStmt}
import lang.verification.Predicate.*
import lang.verification.PropertyKind.*

private[verification] trait VerificationChecks:
  def proveAll(conditions: List[VerificationCondition], kind: PropertyKind): Unit
  final def prove(condition: VerificationCondition, kind: PropertyKind): Unit = proveAll(List(condition), kind)
  def satisfiable(condition: VerificationCondition): Boolean
  def consistent(condition: VerificationCondition, failure: String): Unit
  def abort(message: String, source: Option[SourceRef], outcome: PropertyOutcome): Nothing
  def assume(block: BlockDef): Unit
  def useFlow(flow: Flow, ancestors: Set[String]): Unit

private[verification] final class VerificationScope(program: ProgramDef):
  val sources = program.sources
  val blocks = program.blocks.map(b => b.name -> b).toMap
  val flows = program.flows.map(f => f.name -> f).toMap
  val ordered = program.orderedFlows.map(f => f.name -> f).toMap
  val structs = program.structs.map(s => s.name -> s).toMap

/** Symbolically execute normalized regions. Discharge preconditions before adding any facts about a call. Each
  * independently verified flow has its own symbolic state, including when reached through another flow.
  */
private[verification] final class VerificationConditionGenerator(
    program: VerificationScope,
    checks: VerificationChecks
):
  import checks.{assume, prove, satisfiable, useFlow}
  private type Bindings = Map[String, Predicate]
  import program.{blocks, flows, ordered, structs}

  private def fields(port: Port): List[Port] = FlowContracts.fields(port, structs)

  // Aggregate references only identify immutable inputs in the execution environment.
  // Both solvers receive scalar fields, including in counterexample observations.
  private def scalars(env: Bindings): Bindings = env.flatMap {
    case (name, ref: Ref) if !ContractTypeChecker.supported(ref.tpe) =>
      fields(Port(name, ref.tpe)).map { p =>
        p.name -> Ref(ref.name + p.name.drop(name.length), p.tpe)
      }
    case pair => List(pair)
  }

  private def fail(message: String, source: Option[SourceRef]): Nothing =
    checks.abort(message, source, PropertyOutcome.Failed)

  private def unsupported(name: String, reason: String): Nothing =
    checks.abort(s"Unsupported verification of '$name' ($reason)", program.sources.callable(name),
      PropertyOutcome.Inconclusive)

  private def signature(name: String, inputs: List[Port], output: Port): Unit =
    if inputs.map(_.name).distinct.size != inputs.size then unsupported(name, "duplicate parameters")
    (output :: inputs).foreach { port =>
      if !ContractTypeChecker.supported(port.tpe) then unsupported(name, s"type ${port.tpe} on '${port.name}'")
    }

  private def consistent(name: String, clauses: List[ContractClause], description: String): Unit =
    if clauses.nonEmpty then
      val source = Some(clauses.last.source)
      val query = VerificationCondition(name, description, source, clauses.map(_.predicate), Truth(false))
      checks.consistent(query, s"Unsatisfiable $description for '$name'")

  def checkContract(name: String, contract: Contract): Unit =
    consistent(name, contract.requires, "preconditions")
    if contract.ensures.nonEmpty then
      consistent(name, contract.clauses, "combined preconditions and postconditions")

  private def postconditions(
      callable: String,
      contract: Contract,
      inputs: Bindings,
      result: Predicate,
      facts: List[Predicate]
  ): Unit =
    val bindings = scalars(inputs).updated("result", result)
    val goals = contract.ensures.map { clause =>
      val goal = clause.predicate.substitute(bindings)
      VerificationCondition(callable, clause.expression, Some(clause.source), facts, goal, bindings, clause.proof)
    }
    checks.proveAll(goals, Ensures)

  private def parameters(ports: List[Port]): Bindings = ports.map(p => p.name -> Ref(p.name, p.tpe)).toMap

  def verifyBlock(ir: BlockImplementation): Unit =
    val block = ir.block
    consistent(block.name, block.contract.requires, "preconditions")
    // Fresh immutable locals are definitions. Keeping them as equations avoids exponential substitution.
    val definitions = ir.bindings.map { (name, value) => Binary(Operator.Eq, Ref(name, value.tpe), value) }
    val facts = block.contract.requires.map(_.predicate) ++ definitions
    postconditions(s"Block ${block.name}", block.contract, parameters(block.inputs), ir.result, facts)

  def verifyFlow(flow: Flow, ancestors: Set[String]): Unit =
    if ancestors.contains(flow.name) then unsupported(flow.name, "recursive dependency")
    signature(flow.name, flow.inputs.flatMap(fields), flow.output)
    if flow.effectiveEffects.nonEmpty then unsupported(flow.name, "effectful flow")
    consistent(flow.name, flow.contract.requires, "preconditions")
    new Execution(flow).run(ancestors)

  private final class Execution(target: Flow):
    private val inputs: Bindings = parameters(target.inputs)
    private var facts = target.contract.requires.map(_.predicate)
    private var nextId = 0

    private def fresh(tpe: FormosaType): Predicate =
      nextId += 1
      Ref(s"#$nextId", tpe)

    private def check(
        clauses: List[ContractClause],
        bindings: Bindings,
        observations: Bindings,
        kind: PropertyKind
    )(label: ContractClause => String): Unit =
      val observed = scalars(observations)
      val goals = clauses.map { clause =>
        val goal = clause.predicate.substitute(bindings)
        VerificationCondition(s"Flow ${target.name}", label(clause), Some(clause.source), facts, goal, observed)
      }
      checks.proveAll(goals, kind)

    def run(ancestors: Set[String]): Unit =
      if target.contract.invariants.nonEmpty then verifyLoop(ancestors + target.name)
      else
        target.contract.decreases.foreach(measure => nonnegative(measure, scalars(inputs)))
        finish(execute(target, inputs, ancestors))

    private def finish(result: Predicate): Unit =
      expect(result, target.output.tpe, s"output of '${target.name}'")
      postconditions(s"Flow ${target.name}", target.contract, inputs, result, facts)

    private def nonnegative(measure: ContractClause, state: Bindings): Unit =
      val term = measure.predicate
      val goal = Binary(Operator.Ge, term, Number(0, term.tpe))
      check(List(measure.copy(predicate = goal)), state, state, Decreases)(c => s"nonnegative measure ${c.expression}")

    private def decrease(measure: ContractClause, before: Bindings, after: Bindings, site: String): Unit =
      val old = measure.predicate.substitute(before)
      val next = measure.predicate.substitute(after)
      val label = s"strict decrease of ${measure.expression} at $site"
      val goal = Binary(Operator.And, Binary(Operator.Ge, next, Number(0, next.tpe)), Binary(Operator.Lt, next, old))
      val observed = before ++ Map("measure before" -> old, "measure after" -> next)
      val vc = VerificationCondition(s"Flow ${target.name}", label, Some(measure.source), facts, goal, observed)
      prove(vc, Decreases)

    /** One inductive step covers arbitrarily many iterations. No entry-state equality is assumed at the head. */
    private def verifyLoop(stack: Set[String]): Unit =
      val measure = target.contract.decreases.getOrElse(unsupported(target.name, "loop lacks @decreases"))
      def malformed(): Nothing = unsupported(target.name, "expected a final loop producing the output")
      val sourceNames = target.statements.lastOption match
        case Some(FlowStmt.Let(FlowBinding(_, FlowExpr.Loop(bs, _), _))) => bs.map(_.name)
        case _ => malformed()
      val stmts = ordered.getOrElse(target.name, malformed()).statements
      val (bindings, body) = stmts.lastOption match
        case Some(OrderedStmt.Let(OrderedBinding(name, OrderedValue.Loop(bs, region))))
            if name == target.output.name && bs.size == sourceNames.size => (bs, region)
        case _ => malformed()
      val outer = statements(stmts.init, inputs, stack)
      val initial = bindings.map(b => atom(b.initialValue, outer))
      val head = initial.map(p => fresh(p.tpe))
      def state(values: List[Predicate]): Bindings = scalars(inputs) ++ sourceNames.zip(values)
      def establish(values: List[Predicate], label: String): Unit =
        val scope = state(values)
        check(target.contract.invariants, scope, scope, Invariant)(c => s"$label invariant ${c.expression}")
      establish(initial, "initial")
      val arbitrary = state(head)
      facts = target.contract.invariants.map(_.predicate.substitute(arbitrary)) ++ facts
      nonnegative(measure, arbitrary)
      val local = outer ++ bindings.map(_.name).zip(head)
      var exits = 0

      def visit(region: OrderedRegion, env: Bindings): Unit =
        val current = statements(region.statements, env, stack)
        region.result match
          case OrderedValue.Yield(rhs) =>
            exits += 1
            finish(value(rhs, current, stack))
          case OrderedValue.Recur(args) =>
            if args.size != head.size then malformed()
            val next = args.zip(head).map((a, p) => expect(atom(a, current), p.tpe, "recur argument"))
            establish(next, "preserved")
            decrease(measure, arbitrary, state(next), "recur")
          case OrderedValue.Condition(cond, yes, no, false) =>
            val test = expect(atom(cond, current), Bool, "loop condition")
            val before = facts
            def branch(guard: Predicate, nested: OrderedRegion): Unit =
              facts = guard :: before
              val source = Some(measure.source)
              val query = VerificationCondition(target.name, "loop reachability", source, facts, Truth(false))
              if satisfiable(query) then visit(nested, current)
              facts = before
            branch(test, yes)
            branch(Not(test), no)
          case _ => malformed()

      visit(body, local)
      if exits == 0 then fail(s"No reachable yield in '${target.name}'", Some(measure.source))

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
      case OrderedAtom.Literal(FlowLiteral.Variant(d, name)) => Number(d.variants.indexOf(name).toLong, d)
      case OrderedAtom.Literal(FlowLiteral.Bool(b))  => Truth(b)
      case OrderedAtom.Field(owner, field) =>
        atom(owner, env) match
          case Ref(_, FormosaType.Array(_, size)) if field == "length" => Number(size, Int32)
          case Ref(name, tpe: FormosaType.Named) =>
            val key = s"$name.$field"
            fields(Port(name, tpe)).find(_.name == key).map(p => Ref(key, p.tpe))
              .getOrElse(unsupported(target.name, s"unknown field '$key'"))
          case _ => unsupported(target.name, "expected a struct input")
      case OrderedAtom.Index(array, index, _) =>
        val offset = expect(atom(index, env), Int32, "array index")
        val items = array match
          case OrderedAtom.Array(values, _) => values.map(atom(_, env))
          case _ =>
            atom(array, env) match
              case Ref(name, tpe: FormosaType.Array) => fields(Port(name, tpe)).map(p => Ref(p.name, p.tpe))
              case _ => unsupported(target.name, "expected an array input or literal")
        read(items, offset)
      case OrderedAtom.Equal(l, r) =>
        val left = atom(l, env)
        val right = atom(r, env)
        if !ContractTypeChecker.supported(left.tpe) then unsupported(target.name, "aggregate equality")
        // Normalized match compares integer literals at the wider width.
        (left, right) match
          case (Number(n, Int32), _) if right.tpe == Int64 => Binary(Operator.Eq, Number(n, Int64), right)
          case (_, Number(n, Int32)) if left.tpe == Int64  => Binary(Operator.Eq, left, Number(n, Int64))
          case (_, Number(_, Int64)) if left.tpe == Int32  => Truth(false) // out-of-range case literal
          case _ => Binary(Operator.Eq, left, expect(right, left.tpe, "match"))
      case OrderedAtom.Text(_) => unsupported(target.name, "interpolated strings")
      case OrderedAtom.Negate(arg) =>
        val term = atom(arg, env)
        if term.tpe != Int32 && term.tpe != Int64 then unsupported(target.name, s"negation of ${term.tpe}")
        Neg(term)
      case OrderedAtom.Binary(op, l, r) =>
        val left = atom(l, env)
        val right = expect(atom(r, env), left.tpe, s"right side of '${op.token}'")
        if !ContractTypeChecker.supported(left.tpe) then
          unsupported(target.name, s"operator '${op.token}' on ${left.tpe}")
        val term = op match
          case FlowOperator.Add => Operator.Add
          case FlowOperator.Sub => Operator.Sub
          case FlowOperator.Mul => Operator.Mul
          case FlowOperator.Eq  => Operator.Eq
          case FlowOperator.Ne  => Operator.Ne
          case FlowOperator.Lt  => Operator.Lt
          case FlowOperator.Le  => Operator.Le
          case FlowOperator.Gt  => Operator.Gt
          case FlowOperator.Ge  => Operator.Ge
          case FlowOperator.Div | FlowOperator.Mod => unsupported(target.name, s"operator '${op.token}'")
        Binary(term, left, right)
      case OrderedAtom.Array(_, _: FormosaType.ListOf) | _: OrderedAtom.Part => unsupported(target.name, "lists")
      case _ => unsupported(target.name, s"only int, long, bool and enum values are supported, found $value")

    private def read(items: List[Predicate], index: Predicate): Predicate =
      if items.isEmpty || items.size > FlowContracts.maxArraySize ||
          !ContractTypeChecker.supported(items.head.tpe) || items.exists(_.tpe != items.head.tpe) then
        unsupported(target.name, s"expected 1 to ${FlowContracts.maxArraySize} homogeneous scalar elements")
      val lower = Binary(Operator.Ge, index, Number(0, Int32))
      val upper = Binary(Operator.Lt, index, Number(items.size, Int32))
      val label = s"index in [0, ${items.size})"
      prove(VerificationCondition(s"Flow ${target.name}", label, program.sources.flows.get(target.name),
        facts, Binary(Operator.And, lower, upper), scalars(inputs).updated("index", index)), Bounds)
      // The proven bound makes the final default arm exhaustive.
      items.init.zipWithIndex.foldRight(items.last) { case ((item, i), rest) =>
        Choose(Binary(Operator.Eq, index, Number(i, Int32)), item, rest)
      }

    /** Run both reachable branches and join their results. */
    private def fork(
        test: Predicate,
        yes: () => List[Predicate],
        no: () => List[Predicate]
    ): List[Predicate] =
      val before = facts
      def branch(guard: Predicate, run: () => List[Predicate]): Option[(List[Predicate], List[Predicate])] =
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
          val results = run()
          val added = facts.take(facts.length - path.length)
          results -> added.map(fact => Binary(Operator.Implies, guard, fact))
        }
      val positive = branch(test, yes)
      val negative = branch(Not(test), no)
      facts = positive.toList.flatMap(_._2) ++ negative.toList.flatMap(_._2) ++ before
      (positive, negative) match
        case (Some((as, _)), Some((bs, _))) =>
          as.zip(bs).map { (a, b) =>
            if !ContractTypeChecker.supported(a.tpe) then
              if a == b then a else unsupported(target.name, "aggregate conditional result")
            else
              val result = fresh(a.tpe)
              facts = Binary(Operator.Eq, result, Choose(test, a, expect(b, a.tpe, "if branches"))) :: facts
              result
          }
        case (Some((as, _)), None) => as
        case (None, Some((bs, _))) => bs
        case _                     => unsupported(target.name, "inconsistent assumptions at conditional")

    private def statements(stmts: List[OrderedStmt], initial: Bindings, stack: Set[String]): Bindings =
      stmts.foldLeft(initial) {
        case (env, OrderedStmt.Let(OrderedBinding(name, rhs))) =>
          val term = value(rhs, env, stack)
          rhs match
            // Name computed operands so that reusing them in later statements doesn't copy the whole term.
            case OrderedValue.Atom(_: OrderedAtom.Binary | _: OrderedAtom.Negate) =>
              val result = fresh(term.tpe)
              facts = Binary(Operator.Eq, result, term) :: facts
              env.updated(name, result)
            case _ => env.updated(name, term)
        case (env, OrderedStmt.Branch(names, cond, yes, no)) =>
          val test = expect(atom(cond, env), Bool, "if condition")
          def results(block: OrderedBlock)(): List[Predicate] =
            val local = statements(block.statements, env, stack)
            block.values.map(atom(_, local))
          env ++ names.zip(fork(test, results(yes), results(no)))
        case (_, _: OrderedStmt.Repeat) => unsupported(target.name, "'while', 'for' and list functions, use an annotated 'loop'")
        case (env, OrderedStmt.Discard(rhs)) =>
          value(rhs, env, stack)
          env
      }

    private def value(rhs: OrderedValue, env: Bindings, stack: Set[String]): Predicate = rhs match
      case OrderedValue.Atom(a)              => atom(a, env)
      case OrderedValue.Call(id, name, args) => call(id, name, args.map(atom(_, env)), stack)
      case OrderedValue.Condition(cond, yes, no, false) =>
        val test = expect(atom(cond, env), Bool, "if condition")
        def result(region: OrderedRegion)(): List[Predicate] =
          val local = statements(region.statements, env, stack)
          List(value(region.result, local, stack))
        fork(test, result(yes), result(no)).head
      case OrderedValue.Condition(_, _, _, true) => unsupported(target.name, "unit match")
      case _                                     => unsupported(target.name, "loops and loop control")

    private def call(id: CallId, name: String, args: List[Predicate], stack: Set[String]): Predicate =
      val recursive = name == target.name && target.contract.decreases.isDefined && target.contract.invariants.isEmpty
      if stack.contains(name) && !recursive then unsupported(name, "recursive dependency")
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
          signature(name, flow.inputs.flatMap(fields), flow.output)
          if flow.contract.ensures.nonEmpty && !recursive then useFlow(flow, stack)
          (flow.inputs, flow.output, flow.contract)

      if ports.size != args.size then unsupported(name, s"expected ${ports.size} arguments, got ${args.size}")
      val bindings = ports
        .zip(args)
        .map { (port, arg) =>
          port.name -> expect(arg, port.tpe, s"argument '${port.name}' of '$name'")
        }
        .toMap
      val arguments = scalars(bindings)
      if contract.requires.nonEmpty then
        val observed = arguments.map((param, value) => s"$name.$param" -> value)
        check(contract.requires, arguments, inputs ++ observed, Precondition) { clause =>
          s"$name precondition ${clause.expression} at ${id.value}"
        }
      // Only smaller invocations can use the contract as an induction hypothesis.
      if recursive then decrease(contract.decreases.get, scalars(inputs), arguments, id.value)
      if contract.ensures.isEmpty then execute(flows(name), bindings, stack)
      else
        val result = fresh(output.tpe)
        val all = arguments.updated("result", result)
        facts = contract.ensures.map(_.predicate.substitute(all)) ++ facts
        val source = Some(contract.ensures.last.source)
        val query = VerificationCondition(name, "call consistency", source, facts, Truth(false))
        checks.consistent(query, s"Inconsistent postconditions at ${id.value}")
        result
