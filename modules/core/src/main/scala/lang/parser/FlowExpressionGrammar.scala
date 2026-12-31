package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.model.FormosaType
import lang.model.flow.{FlowLiteral, FlowOperator, NodeInfo}
import lang.parser.ParserKit.*

/** fastparse grammar for Formosa flow *expressions* — the part of a flow body that fits on a single line.
  *
  * Multi-line expressions (do/loop/match/if-else-on-its-own-line) are assembled by [[FlowBodyParser]], which reaches
  * back into this grammar via [[inlineFlowExpr]] and [[loopHeaderExpr]] to parse the inline fragments.
  *
  * Operator precedence (loosest first):
  *   - `if/then/else` (always top-level)
  *   - `or`
  *   - `and`
  *   - `not` (right-associative unary)
  *   - one comparison (`==`, `!=`, `<`, `<=`, `>`, `>=`) or enum membership `in {A, B}`
  *   - `+`, `-`
  *   - `*`, `/`, `%`
  *   - unary `-`
  *   - postfix `.field` / `[index]` / `.function(x => ...)`
  *   - primary: interpolated string, call, literal, struct, array, parens, var
  *
  * Loop-control expressions (`yield`, `recur`) are also accepted at the top of [[flowExpr]] so that they can appear
  * as right-hand sides of let-bindings or as the result of a region.
  *
  * @param lines source lines of the parsed text, which every node records in its [[NodeInfo]]
  */
private[parser] final class FlowExpressionGrammar(lines: SourceLines):

  /** Keywords that are not legal identifiers because they introduce or combine flow expressions. */
  private val flowOperatorKeywords = Set("and", "or", "not")

  // ───── public entry points ─────────────────────────────────────────────────

  private def flowExpr[$: P]: P[RawFlowExpr] = P(yieldExpr | recurExpr | ifExpr | orExpr)

  /** Match a flow expression followed by `End`. Used by [[FlowBodyParser]] for inline fragments. */
  def inlineFlowExpr[$: P]: P[RawFlowExpr] = P(flowExpr ~ End)

  /** Match a case-arm literal pattern followed by `End`. */
  def inlineCaseLiteral[$: P]: P[FlowLiteral] = P(caseLiteral ~ End)

  /** Parses the header of a `loop (a = expr1, b = expr2):` line and returns the binding list. */
  def loopHeaderExpr[$: P]: P[List[(String, RawFlowExpr)]] =
    P(
      "loop" ~ ws.rep ~ "(" ~ ws.rep ~
        loopBinding.rep(sep = ws.rep ~ "," ~ ws.rep).map(_.toList) ~
        ws.rep ~ ")" ~ ws.rep ~ ":" ~ End
    )

  // ───── lowering helpers shared between if/match and the and/or/not rules ───

  private def info(at: SourceOffset, keyword: Option[String] = None): NodeInfo =
    NodeInfo(lines.at(at), keyword = keyword)

  private def boolLiteralExpr(value: Boolean)(using NodeInfo): RawFlowExpr =
    RawFlowExpr.Literal(FlowLiteral.Bool(value))

  /** `not e` desugars to `if e then false else true`. */
  private def notExprFrom(at: SourceOffset, inner: RawFlowExpr): RawFlowExpr =
    given NodeInfo = info(at, Some("not"))
    RawFlowExpr.IfThenElse(inner, boolLiteralExpr(false), boolLiteralExpr(true))

  /** `a and b` desugars to `if a then b else false`. */
  private def andExprFrom(lhs: RawFlowExpr, at: SourceOffset, rhs: RawFlowExpr): RawFlowExpr =
    given NodeInfo = info(at, Some("and"))
    RawFlowExpr.IfThenElse(lhs, rhs, boolLiteralExpr(false))

  /** `a or b` desugars to `if a then true else b`. */
  private def orExprFrom(lhs: RawFlowExpr, at: SourceOffset, rhs: RawFlowExpr): RawFlowExpr =
    given NodeInfo = info(at, Some("or"))
    RawFlowExpr.IfThenElse(lhs, boolLiteralExpr(true), rhs)

  // ───── identifier and keyword recognisers ──────────────────────────────────

  private def flowIdent[$: P]: P[String] = P(ident.filter(name => !flowOperatorKeywords.contains(name)))

  /** Matches `keyword` only when it is not immediately followed by an identifier character — prevents `andy` from
    * being parsed as `and y`.
    */
  private def flowKeyword[$: P](keyword: String): P[Unit] =
    P(keyword ~ !CharIn("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_"))

  // ───── primary expressions ─────────────────────────────────────────────────

  private def callExpr[$: P]: P[RawFlowExpr] =
    P(offset ~ flowIdent ~ ws.rep ~ exprList).map((at, name, args) => RawFlowExpr.Call(name, args)(using info(at)))

  private def varExpr[$: P]: P[RawFlowExpr] =
    P(offset ~ flowIdent).map((at, name) => RawFlowExpr.Var(name)(using info(at)))

  private def structLiteralFieldName[$: P]: P[String] = P(stringLiteral | ident)

  private def structLiteralField[$: P]: P[(String, RawFlowExpr)] =
    P(structLiteralFieldName ~ ws.rep ~ CharIn("=:") ~ ws.rep ~ flowExpr)

  private def loopBinding[$: P]: P[(String, RawFlowExpr)] =
    P(bindingTarget ~ ws.rep ~ "=" ~ ws.rep ~ flowExpr).map {
      case (name, None, expr)      => name -> expr
      case (name, Some(tpe), expr) => name -> RawFlowExpr.Ascribed(expr, tpe)
    }

  private def bindingTarget[$: P]: P[(String, Option[FormosaType])] =
    P(ident ~ (ws.rep ~ ":" ~ ws.rep ~ typeName).?)

  /** The left side of a binding, such as `x` or `x: list<int>`. */
  def inlineBindingTarget[$: P]: P[(String, Option[FormosaType])] =
    P(ws.rep ~ bindingTarget ~ ws.rep ~ End)

  private def structLiteralExpr[$: P]: P[RawFlowExpr] =
    P(
      offset ~ "{" ~ ws.rep ~
        structLiteralField.rep(sep = ws.rep ~ "," ~ ws.rep).map(_.toList) ~
        ws.rep ~ "}"
    ).map((at, fields) => RawFlowExpr.StructLiteral(fields)(using info(at)))

  /** `with` is a keyword only here, after the updated value. */
  private def structUpdateExpr[$: P]: P[RawFlowExpr] =
    P(
      "{" ~ ws.rep ~ offset ~ postfixExpr ~ ws.rep(1) ~ flowKeyword("with") ~ ws.rep ~
        structLiteralField.rep(1, sep = ws.rep ~ "," ~ ws.rep).map(_.toList) ~
        ws.rep ~ "}"
    ).map((at, base, fields) => RawFlowExpr.StructUpdate(base, fields, at)(using info(at)))

  /** Parses an array or list literal. Without `list<...>` the type is inferred later from context or element values. */
  private def arrayLiteralExpr[$: P]: P[RawFlowExpr] =
    P(
      offset ~ listType.map(_.elementType).? ~ "[" ~ ws.rep ~
        (flowExpr ~ (ws.rep ~ "," ~ ws.rep ~ flowExpr).rep).?.map {
          case None            => Nil
          case Some((h, tail)) => h :: tail.toList
        } ~
        ws.rep ~ "]"
    ).map((at, element, items) => RawFlowExpr.ArrayLiteral(items, element, at)(using info(at)))

  private def parenExpr[$: P]: P[RawFlowExpr] = P("(" ~ ws.rep ~ flowExpr ~ ws.rep ~ ")")

  /** Interpolated string. Text without braces is an ordinary string literal. */
  private def formatExpr[$: P]: P[RawFlowExpr] =
    P(
      offset ~ "f\"" ~/ (
        (offset ~ formatText).map((at, text) => RawFlowExpr.Literal(FlowLiteral.Str(text))(using info(at))) |
          ("{" ~/ ws.rep ~ (ifExpr | orExpr) ~ ws.rep ~ "}")
      ).rep.map(_.toList) ~ "\""
    ).map {
      case (at, Nil) => RawFlowExpr.Literal(FlowLiteral.Str(""))(using info(at))
      case (_, List(text @ RawFlowExpr.Literal(FlowLiteral.Str(_)))) => text
      case (at, parts)                                                => RawFlowExpr.Format(parts, at)(using info(at))
    }

  private def literalExpr[$: P]: P[RawFlowExpr] =
    P(offset ~ (boolLiteral | unitLiteral | numberLiteral | stringLiteral.map(FlowLiteral.Str.apply)))
      .map((at, value) => RawFlowExpr.Literal(value)(using info(at)))

  private def primaryExpr[$: P]: P[RawFlowExpr] =
    P(
      formatExpr |
        arrayLiteralExpr |
        callExpr |
        literalExpr |
        structLiteralExpr |
        structUpdateExpr |
        parenExpr |
        varExpr
    )

  // ───── compound expressions ────────────────────────────────────────────────

  private def ifExpr[$: P]: P[RawFlowExpr] =
    P(
      offset ~ "if" ~ ws.rep(1) ~ flowExpr ~ ws.rep(1) ~
        "then" ~ ws.rep(1) ~ flowExpr ~ ws.rep(1) ~
        "else" ~ ws.rep(1) ~ flowExpr
    ).map((at, cond, yes, no) => RawFlowExpr.IfThenElse(cond, yes, no)(using info(at)))

  private def caseLiteral[$: P]: P[FlowLiteral] =
    P(boolLiteral | numberLiteral | stringLiteral.map(FlowLiteral.Str.apply) |
      ident.map(name => FlowLiteral.Pattern(name, false)))

  private def yieldExpr[$: P]: P[RawFlowExpr] =
    P(offset ~ "yield" ~ ws.rep(1) ~ flowExpr).map((at, value) => RawFlowExpr.Yield(value)(using info(at)))

  private def recurExpr[$: P]: P[RawFlowExpr] =
    P(offset ~ "recur" ~ ws.rep ~ exprList).map((at, args) => RawFlowExpr.Recur(args)(using info(at)))

  /** `x => x + 1` or `(sum, x) => sum + x`, accepted only as an argument. */
  private def lambdaExpr[$: P]: P[RawFlowExpr] =
    P(
      offset ~ (flowIdent.map(List(_)) |
        ("(" ~ ws.rep ~ flowIdent.rep(1, sep = ws.rep ~ "," ~ ws.rep).map(_.toList) ~ ws.rep ~ ")")) ~
        ws.rep ~ "=>" ~/ ws.rep ~ (ifExpr | orExpr)
    ).map((at, params, body) => RawFlowExpr.Lambda(params, body)(using info(at)))

  /** Arguments of a list function, or of a call with a prefix such as `strings.length(name)`. */
  private def methodArgs[$: P]: P[List[RawFlowExpr]] =
    P("(" ~ ws.rep ~ argument.rep(sep = ws.rep ~ "," ~ ws.rep).map(_.toList) ~ ws.rep ~ ")")

  /** Parses left-associative field access, indexing and list function chains such as `state.items[0].x`. */
  private def postfixExpr[$: P]: P[RawFlowExpr] =
    P(
      primaryExpr ~ (
        (ws.rep ~ "." ~ ws.rep ~ offset ~ ident ~ methodArgs).map(RawPostfix.Method(_, _, _)) |
          (ws.rep ~ "." ~ ws.rep ~ offset ~ ident).map(RawPostfix.Field(_, _)) |
          (ws.rep ~ offset ~ "[" ~ ws.rep ~ flowExpr ~ ws.rep ~ "]").map(RawPostfix.Index(_, _))
      ).rep
    ).map { case (base, postfixes) =>
      postfixes.foldLeft(base) {
        case (target, RawPostfix.Field(at, name)) => RawFlowExpr.Field(target, name)(using info(at))
        case (target, RawPostfix.Index(at, indexExpr)) => RawFlowExpr.Index(target, indexExpr, at)(using info(at))
        case (target, RawPostfix.Method(at, name, args)) => RawFlowExpr.Method(target, name, args, at)(using info(at))
      }
    }

  private type Operator = (SourceOffset, FlowOperator)

  private def offset[$: P]: P[SourceOffset] = P(Index).map(SourceOffset(_))

  private def operator(token: String): FlowOperator = FlowOperator.values.find(_.token == token).get

  private def multiplicativeOp[$: P]: P[Operator] = P(offset ~ CharIn("*/%").!.map(operator))

  private def additiveOp[$: P]: P[Operator] = P(offset ~ CharIn("+\\-").!.map(operator))

  private def comparisonOp[$: P]: P[Operator] =
    P(offset ~ StringIn("==", "!=", "<=", ">=", "<", ">").!.map(operator))

  private def negateExpr[$: P]: P[RawFlowExpr] =
    P(postfixExpr | (offset ~ "-" ~ ws.rep ~ negateExpr).map((at, arg) => RawFlowExpr.Negate(arg, at)(using info(at))))

  private def infixChain(first: RawFlowExpr, rest: Seq[(SourceOffset, FlowOperator, RawFlowExpr)]): RawFlowExpr =
    rest.foldLeft(first) { case (left, (at, op, right)) => RawFlowExpr.Binary(op, left, right, at)(using info(at)) }

  private def multiplicativeExpr[$: P]: P[RawFlowExpr] =
    P(negateExpr ~ (ws.rep ~ multiplicativeOp ~ ws.rep ~ negateExpr).rep).map(infixChain(_, _))

  private def additiveExpr[$: P]: P[RawFlowExpr] =
    P(multiplicativeExpr ~ (ws.rep ~ additiveOp ~ ws.rep ~ multiplicativeExpr).rep).map(infixChain(_, _))

  private def comparisonExpr[$: P]: P[RawFlowExpr] =
    P(additiveExpr ~ (ws.rep ~ comparisonOp ~ ws.rep ~ additiveExpr).rep).map { (left, rest) =>
      if rest.size > 1 then sys.error("Comparisons cannot be chained. Combine them with 'and' or add parentheses")
      infixChain(left, rest)
    }

  private def membershipExpr[$: P]: P[RawFlowExpr] =
    P(comparisonExpr ~ (ws.rep(1) ~ offset ~ flowKeyword("in") ~/ ws.rep ~ "{" ~ ws.rep ~
      ident.rep(1, sep = ws.rep ~ "," ~ ws.rep) ~ ws.rep ~ "}").?).map {
      case (target, None) => target
      case (target, Some((at, names))) =>
        given NodeInfo = info(at)
        val arms = names.toList.map(name => RawMatchArm(FlowLiteral.Pattern(name, true), boolLiteralExpr(true)))
        RawFlowExpr.Match(target, arms, Some(boolLiteralExpr(false)))
    }

  private def unaryExpr[$: P]: P[RawFlowExpr] =
    P((offset ~ flowKeyword("not") ~/ ws.rep ~ unaryExpr).map(notExprFrom(_, _)) | membershipExpr)

  private def andExpr[$: P]: P[RawFlowExpr] =
    P(unaryExpr ~ (ws.rep(1) ~ offset ~ flowKeyword("and") ~ ws.rep(1) ~ unaryExpr).rep).map { case (head, tail) =>
      tail.foldLeft(head) { case (left, (at, right)) => andExprFrom(left, at, right) }
    }

  private def orExpr[$: P]: P[RawFlowExpr] =
    P(andExpr ~ (ws.rep(1) ~ offset ~ flowKeyword("or") ~ ws.rep(1) ~ andExpr).rep).map { case (head, tail) =>
      tail.foldLeft(head) { case (left, (at, right)) => orExprFrom(left, at, right) }
    }

  // ───── call-site arg lists ─────────────────────────────────────────────────

  private def argument[$: P]: P[RawFlowExpr] = P(lambdaExpr | callArg)

  /** Accepts named (`name=expr`) or positional argument forms; named labels are currently discarded. */
  private def callArg[$: P]: P[RawFlowExpr] =
    P((ident ~ ws.rep ~ "=" ~ !CharIn("=>") ~ ws.rep ~ (lambdaExpr | flowExpr)).map(_._2) | flowExpr)

  /** Parses a comma-separated list of flow expressions inside parens: `(a, 1, add(b, 2))` or `()`. */
  private def exprList[$: P]: P[List[RawFlowExpr]] =
    P(
      "(" ~ ws.rep ~
        (argument ~ (ws.rep ~ "," ~ ws.rep ~ argument).rep).?.map {
          case None            => Nil
          case Some((h, tail)) => h :: tail.toList
        } ~
        ws.rep ~ ")"
    )

  // ───── helper ADT for postfix chains ───────────────────────────────────────

  private sealed trait RawPostfix
  private object RawPostfix:
    final case class Field(at: SourceOffset, name: String) extends RawPostfix
    final case class Index(at: SourceOffset, expr: RawFlowExpr) extends RawPostfix
    final case class Method(at: SourceOffset, name: String, args: List[RawFlowExpr]) extends RawPostfix
