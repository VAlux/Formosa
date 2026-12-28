package lang.parser

import lang.model.{FormosaType, Port}
import lang.model.flow.Flow.FlowBinding
import lang.model.flow.{Flow, FlowExpr, FlowStmt}

private[lang] object FlowParser:
  /** Converts the surface flow AST into the typed [[Flow]] AST. See [[FlowLowering]] for details. */
  def toFlowSource(raw: RawFlow): Flow = FlowLowering.toFlowSource(raw)

  /** Parses statements that belong to a test body (no inputs, unit output). Used by [[TestParser]]. Takes and returns
    * the variables declared with `var`, because assertions split a test body into several parts.
    */
  private[lang] def parseTestStatements(
      ownerName: String,
      bodyText: String,
      mutableVars: List[String] = Nil,
      sourceAt: Int => Option[lang.SourceRef] = _ => None
  ): (List[FlowStmt], List[String]) =
    if bodyText.trim.isEmpty then (Nil, mutableVars)
    else
      val raw = FlowBodyParser.parse(
        ownerName,
        Nil,
        Port("_", FormosaType.Unit),
        if bodyText.endsWith("\n") then bodyText else bodyText + "\n",
        None,
        sourceAt
      )
      FlowLowering.toTestStatements(raw, mutableVars)

  /** Parses a single expression appearing in a test (e.g. inside `expect`). */
  private[lang] def parseTestExpr(
      ownerName: String,
      text: String,
      sourceAt: Int => Option[lang.SourceRef] = _ => None
  ): FlowExpr =
    parseTestStatements(ownerName, s"__test_expr__ = $text\n", Nil, sourceAt)._1 match
      case List(FlowStmt.Let(FlowBinding("__test_expr__", expr, _))) => expr
      case other => sys.error(s"Could not parse test expression '$text' in '$ownerName': got $other")
