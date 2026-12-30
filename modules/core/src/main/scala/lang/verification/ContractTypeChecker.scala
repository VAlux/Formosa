package lang.verification

import lang.{Port, SourceRef}
import lang.model.{ConstantDef, FormosaType}
import lang.model.flow.FlowLiteral
import lang.model.FormosaType.{Bool, Int32, Int64}
import lang.verification.Operator.*
import lang.verification.Predicate.*

import scala.util.matching.Regex

/** Contract syntax is independent of executable expressions. Resolve each arithmetic subtree at one width, propagating
  * the type of a reference even when it occurs to the right of a literal-only expression.
  */
object ContractTypeChecker:
  def supported(tpe: FormosaType): Boolean = tpe == Bool || integer(tpe) || tpe.isInstanceOf[FormosaType.Finite]
  private def integer(tpe: FormosaType): Boolean = tpe == Int32 || tpe == Int64

  private enum Expr(val offset: Int):
    case Atom(text: String, at: Int) extends Expr(at)
    case Unary(op: String, arg: Expr, at: Int) extends Expr(at)
    case Infix(op: Operator, left: Expr, right: Expr, at: Int) extends Expr(at)
    case Membership(value: Expr, names: List[String], at: Int) extends Expr(at)
    case Conditional(test: Expr, yes: Expr, no: Expr, at: Int) extends Expr(at)

  private val tokens = """[a-zA-Z_][a-zA-Z_0-9]*(?:(?:\.[a-zA-Z_][a-zA-Z_0-9]*)+|\[[0-9]+\])?|[0-9]+|==|!=|<=|>=|\S""".r
  private val operators = Operator.values.map(op => op.token -> op).toMap

  final case class Error(message: String, source: SourceRef) extends RuntimeException(message)

  def check(
      text: String,
      source: SourceRef,
      inputs: List[Port],
      result: Option[FormosaType],
      domains: Map[String, FormosaType.Finite] = Map.empty,
      outputLabel: Option[String] = None,
      constants: Map[String, FlowLiteral] = Map.empty
  ): ContractClause =
    val names = inputs.map(p => p.name -> p.tpe).toMap
    if names.contains("result") then throw Error("Contracted inputs cannot be named 'result'", source)
    if names.size != inputs.size then throw Error("Contracted inputs must have distinct names", source)
    val env = names ++ result.map("result" -> _)
    val alias = outputLabel.filter(_ => result.nonEmpty)
    val visible = constants -- env.keys
    val predicate = expression(
      text,
      source,
      env,
      Bool,
      allowConditional = false,
      domains = domains,
      resultAlias = alias,
      constants = visible
    )
    ContractClause(predicate, source, inlined = substitute(text, visible))

  /** The clause with values in place of constants, for readers who don't have the source file. */
  private def substitute(text: String, constants: Map[String, FlowLiteral]): Option[String] =
    var membership = false
    val result = tokens.replaceAllIn(
      text,
      token =>
        if token.matched == "{" then membership = true
        else if token.matched == "}" then membership = false
        val value = constants.get(token.matched).filterNot(_ => membership).map(ConstantDef.render)
        Regex.quoteReplacement(value.fold(token.matched)(v => if v.startsWith("-") then s"($v)" else v))
    )
    Option.when(result != text)(result)

  private[verification] def expression(
      text: String,
      source: SourceRef,
      env: Map[String, FormosaType],
      expectedType: FormosaType,
      allowConditional: Boolean,
      measure: Boolean = false,
      domains: Map[String, FormosaType.Finite] = Map.empty,
      resultAlias: Option[String] = None,
      constants: Map[String, FlowLiteral] = Map.empty
  ): Predicate =
    val stream = tokens.findAllMatchIn(text).buffered

    def fail(message: String, offset: Int): Nothing =
      throw Error(message, source.copy(column = source.column.map(_ + offset)))

    def current: String = stream.headOption.fold("")(_.matched)

    /** Constants become literal syntax, so they take their width from context like any other literal. */
    def constant(name: String, value: FlowLiteral, at: Int): Expr =
      def number(n: BigInt) =
        if n < 0 then Expr.Unary("-", Expr.Atom((-n).toString, at), at) else Expr.Atom(n.toString, at)
      value match
        case FlowLiteral.Int32(n) => number(n)
        case FlowLiteral.Int64(n) => number(n)
        case FlowLiteral.Bool(b)  => Expr.Atom(b.toString, at)
        case _ => fail(s"Contracts support whole numbers and Booleans, so constant '$name' can't be used here", at)

    def parse(minPrecedence: Int): Expr =
      import Expr.*
      if !stream.hasNext then fail("Expected a contract expression", text.length)
      val token = stream.next()
      val at = token.start
      var left = token.matched match
        case "if" if allowConditional =>
          def until(delimiter: String): Expr =
            val value = parse(1)
            if current != delimiter then fail(s"Expected '$delimiter'", stream.headOption.fold(text.length)(_.start))
            stream.next()
            value
          Conditional(until("then"), until("else"), parse(1), at)
        case "(" =>
          val nested = parse(1)
          if current != ")" then fail("Expected ')' in contract", stream.headOption.fold(text.length)(_.start))
          stream.next()
          nested
        case "not" => Unary("not", parse(4), at)
        case "-"   => Unary("-", parse(9), at)
        case word if (word.head.isLetterOrDigit || word.head == '_') && !operators.contains(word) =>
          constants.get(word).filterNot(_ => env.contains(word)).fold(Atom(word, at))(constant(word, _, at))
        case other => fail(s"Unexpected '$other' in contract", at)
      if current == "in" && minPrecedence <= 6 then
        val offset = stream.next().start
        def consume(token: String): Unit =
          if current != token then fail(s"Expected '$token' in enum membership", offset)
          stream.next()
        consume("{")
        val names = List.newBuilder[String]
        def member(): Unit =
          if !current.matches("[A-Za-z_][A-Za-z0-9_]*") then fail("Expected an enum variant", offset)
          names += stream.next().matched
        member()
        while current == "," do
          consume(",")
          member()
        consume("}")
        left = Membership(left, names.result(), offset)
      while operators.get(current).exists(_.precedence >= minPrecedence) do
        val next = stream.next()
        val op = operators(next.matched)
        val right = parse(if op == Implies then op.precedence else op.precedence + 1)
        left = Infix(op, left, right, next.start)
      left

    def variant(d: FormosaType.Finite, name: String, at: Int): Predicate =
      val index = d.variants.indexOf(name)
      if index < 0 then fail(s"Unknown variant '$d.$name'", at)
      Number(index.toLong, d)

    def resolve(name: String, at: Int): Predicate =
      val binding = if resultAlias.contains(name) then "result" else name
      // An enum from a module has a prefix, as in `files.Kind.Folder`.
      binding.splitAt(binding.lastIndexOf('.').max(0)) match
        case (id, value) if domains.contains(id) && !env.contains(name) => variant(domains(id), value.drop(1), at)
        case _ => Ref(binding, reference(binding, at))

    def reference(name: String, at: Int): FormosaType =
      val tpe = env.getOrElse(name, fail(s"Unknown contract identifier '$name'", at))
      if !supported(tpe) then fail(s"Unsupported contract type '$tpe' for '$name'", at)
      tpe

    // Literal-only arithmetic defaults to int, or long when necessary. A fixed width always wins.
    def hint(expr: Expr): Option[FormosaType] = expr match
      case Expr.Atom("true" | "false", _)           => Some(Bool)
      case Expr.Atom(n, _) if n.head.isDigit        => None
      case Expr.Atom(name, at)                      => Some(resolve(name, at).tpe)
      case Expr.Unary("-", arg, _)                  => hint(arg)
      case Expr.Conditional(_, y, n, _)             => hint(y).orElse(hint(n))
      case Expr.Infix(op, l, r, _) if op.arithmetic => hint(l).orElse(hint(r))
      case _                                        => Some(Bool)

    def needsLong(expr: Expr): Boolean = expr match
      case Expr.Unary("-", Expr.Atom(n, _), _) if n.head.isDigit => !(-BigInt(n)).isValidInt
      case Expr.Atom(n, _) if n.head.isDigit                     => !BigInt(n).isValidInt
      case Expr.Unary(_, arg, _)                                 => needsLong(arg)
      case Expr.Conditional(_, y, n, _)                          => needsLong(y) || needsLong(n)
      case Expr.Infix(_, l, r, _)                                => needsLong(l) || needsLong(r)
      case _                                                     => false

    def number(value: BigInt, tpe: FormosaType, at: Int): Predicate =
      if !integer(tpe) then fail(s"Expected $tpe, found an integer", at)
      if !value.isValidLong || (tpe == Int32 && !value.isValidInt) then
        fail(s"Integer literal $value is out of range for $tpe", at)
      Number(value.longValue, tpe)

    def typed(expr: Expr, expected: FormosaType): Predicate =
      val term = expr match
        case Expr.Atom("true", _)                                   => Truth(true)
        case Expr.Atom("false", _)                                  => Truth(false)
        case Expr.Atom(n, at) if n.head.isDigit                     => number(BigInt(n), expected, at)
        case Expr.Atom(name, at) => resolve(name, at)
        case Expr.Membership(value, names, at) =>
          val domain = hint(value) match
            case Some(d: FormosaType.Finite) => d
            case _ => fail("Membership requires an enum operand", at)
          if names.distinct.size != names.size then fail("Duplicate membership variant", at)
          val target = typed(value, domain)
          names.map(n => Binary(Eq, target, variant(domain, n, at)): Predicate).reduceLeft(Binary(Or, _, _))
        case Expr.Unary("not", arg, _)                              => Not(typed(arg, Bool))
        case Expr.Unary("-", Expr.Atom(n, _), at) if n.head.isDigit => number(-BigInt(n), expected, at)
        case Expr.Unary(_, arg, at) =>
          if !integer(expected) then fail("Unary minus requires an integer", at)
          Neg(typed(arg, expected))
        case Expr.Conditional(test, yes, no, _) =>
          Choose(typed(test, Bool), typed(yes, expected), typed(no, expected))
        case Expr.Infix(op, l, r, at) =>
          val operand = op match
            case And | Or | Implies => Bool
            case Add | Sub | Mul    => expected
            case _                  => hint(l).orElse(hint(r)).getOrElse(if needsLong(expr) then Int64 else Int32)
          if operand.isInstanceOf[FormosaType.Finite] && op != Eq && op != Ne then
            fail(s"Operator '${op.token}' does not support enum operands", at)
          if operand == Bool && op != Eq && op != Ne && op != And && op != Or && op != Implies then
            fail(s"Operator '${op.token}' requires integer operands", at)
          Binary(op, typed(l, operand), typed(r, operand))
      if term.tpe != expected then fail(s"Expected $expected, found ${term.tpe} in contract", expr.offset)
      term

    val parsed = parse(1)
    if stream.hasNext then fail(s"Unexpected '$current' in contract", stream.head.start)
    if measure then
      val width = hint(parsed).getOrElse(if needsLong(parsed) then Int64 else Int32)
      if !integer(width) then fail("@decreases requires an integer measure", parsed.offset)
      typed(parsed, width)
    else typed(parsed, expectedType)
