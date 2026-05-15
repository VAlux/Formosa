package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.model.{FormosaType, Port}
import lang.model.flow.Flow.FlowBinding
import lang.model.flow.{Flow, FlowExpr, FlowStmt}
import lang.parser.ParserKit.*

/** Public surface of the flow parser. Composes three internal stages:
  *
  *   - [[FlowExpressionGrammar]] — fastparse rules for inline expressions.
  *   - [[FlowBodyParser]] — indent-driven reader that consumes the body of a `### Flow:` definition.
  *   - [[FlowLowering]] — converts [[RawFlow]] into the typed [[Flow]] AST with desugared `var`/`:=`/`while`.
  */
private[lang] object FlowParser:

  /** fastparse rule consumed by the top-level [[Parser]] grammar. Reads the heading + metadata + section text and
    * dispatches to [[FlowBodyParser]] and [[TestParser]] for the body and tests respectively.
    */
  def flow[$: P]: P[RawFlow] =
    P(
      for
        header <- flowHeading
        meta <- CallableParserSupport.callableMetadata
        section <- CallableParserSupport.callableSectionText
      yield
        val (name, ins, out) = header
        val (body, tests) = TestParser.parseFlowSection(name, section)
        FlowBodyParser
          .parse(name, ins, out, body, meta.declaredEffects)
          .copy(declaredEffects = meta.declaredEffects, tests = tests)
    )

  /** Converts the surface flow AST into the typed [[Flow]] AST. See [[FlowLowering]] for details. */
  def toFlowSource(raw: RawFlow): Flow = FlowLowering.toFlowSource(raw)

  /** Parses statements that belong to a test body (no inputs, unit output). Used by [[TestParser]]. */
  private[lang] def parseTestStatements(ownerName: String, bodyText: String): List[FlowStmt] =
    if bodyText.trim.isEmpty then Nil
    else
      val raw = FlowBodyParser.parse(
        ownerName,
        Nil,
        Port("_", FormosaType.Unit),
        if bodyText.endsWith("\n") then bodyText else bodyText + "\n",
        None
      )
      toFlowSource(raw).statements

  /** Parses a single expression appearing in a test (e.g. inside `expect`). */
  private[lang] def parseTestExpr(ownerName: String, text: String): FlowExpr =
    parseTestStatements(ownerName, s"__test_expr__ = $text\n") match
      case List(FlowStmt.Let(FlowBinding("__test_expr__", expr))) => expr
      case other => sys.error(s"Could not parse test expression '$text' in '$ownerName': got $other")

  /** Parses `### Flow: Name(params) -> [name:]type`. */
  private def flowHeading[$: P]: P[(String, List[Port], Port)] =
    P(
      "###" ~ ws.rep(1) ~ "Flow:" ~ ws.rep(1) ~ ident ~ ws.rep ~
        portList ~ ws.rep ~ "->" ~ ws.rep ~ outputSpec ~
        CharsWhile(_ != '\n', 0) ~ nl
    ).map { case (name, inputs, (optOutName, tpe)) => (name, inputs, Port(optOutName.getOrElse(name), tpe)) }
