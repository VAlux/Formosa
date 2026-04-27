package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.*
import lang.model.{EffectSet, FormosaType, Port}
import lang.model.flow.Flow.{CallId, FlowBinding, FlowRegion, LoopBinding, LoopBody, MatchArm}
import lang.model.flow.{Flow, FlowExpr, FlowLiteral, FlowStmt}
import lang.parser.ParserShared.*

private[lang] object FlowParser:
  private val flowOperatorKeywords = Set("and", "or", "not")

  def flow[$: P]: P[RawFlow] =
    P(
      for
        header <- flowHeading
        meta <- CallableParserSupport.callableMetadata
        section <- flowSectionText
      yield
        val (name, ins, out) = header
        val (body, tests) = TestParser.parseFlowSection(name, section)
        parseFlowBody(name, ins, out, body, meta.declaredEffects).copy(
          declaredEffects = meta.declaredEffects,
          tests = tests
        )
    )

  /** Converts the currently supported flow syntax into the structured source-flow AST.
    *
    * Call-site identity is assigned in source order, including nested calls.
    */
  def toFlowSource(raw: RawFlow): Flow =
    var nextCallIdx = 0

    def lowerRegion(region: RawFlowRegion): FlowRegion =
      val statements = region.statements.map {
        case RawFlowStmt.Let(name, expr) => FlowStmt.Let(FlowBinding(name, lowerExpr(expr)))
        case RawFlowStmt.Discard(expr)   => FlowStmt.Discard(lowerExpr(expr))
      }
      FlowRegion(statements, lowerExpr(region.result))

    def lowerExpr(expr: RawFlowExpr): FlowExpr = expr match
      case RawFlowExpr.Var(name)      => FlowExpr.Var(name)
      case RawFlowExpr.Literal(value) => FlowExpr.Literal(value)
      case RawFlowExpr.Do(region)     => FlowExpr.Do(lowerRegion(region))
      case RawFlowExpr.Yield(expr)    => FlowExpr.Yield(lowerExpr(expr))
      case RawFlowExpr.Recur(args)    => FlowExpr.Recur(args.map(lowerExpr))
      case RawFlowExpr.Loop(bindings, body) =>
        val loweredBody = lowerRegion(body)
        FlowExpr.Loop(
          bindings.map { case (name, value) => LoopBinding(name, lowerExpr(value)) },
          LoopBody(loweredBody.statements, loweredBody.result)
        )
      case RawFlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
        FlowExpr.IfThenElse(lowerExpr(cond), lowerExpr(thenBranch), lowerExpr(elseBranch))
      case RawFlowExpr.Match(scrutinee, cases, defaultBranch) =>
        FlowExpr.Match(
          lowerExpr(scrutinee),
          cases.map(arm => MatchArm(arm.pattern, lowerExpr(arm.body))),
          defaultBranch.map(lowerExpr),
          requireUnitResult = false
        )
      case RawFlowExpr.StructLiteral(fields) =>
        FlowExpr.StructLiteral(fields.map { case (name, value) => name -> lowerExpr(value) })
      case RawFlowExpr.ArrayLiteral(items) =>
        FlowExpr.ArrayLiteral(items.map(lowerExpr))
      case RawFlowExpr.Field(target, name)  => FlowExpr.Field(lowerExpr(target), name)
      case RawFlowExpr.Index(target, index) => FlowExpr.Index(lowerExpr(target), lowerExpr(index))
      case RawFlowExpr.Call(calleeName, args) =>
        nextCallIdx += 1
        val callId = callIdFor(raw.name, nextCallIdx - 1, calleeName)
        FlowExpr.Call(callId, calleeName, args.map(lowerExpr))

    def lowerExprAsStatement(expr: RawFlowExpr): FlowExpr = expr match
      case RawFlowExpr.Match(scrutinee, cases, None) =>
        FlowExpr.Match(
          lowerExpr(scrutinee),
          cases.map(arm => MatchArm(arm.pattern, lowerExpr(arm.body))),
          Some(FlowExpr.Literal(FlowLiteral.Unit)),
          requireUnitResult = true
        )
      case RawFlowExpr.Match(scrutinee, cases, defaultBranch) =>
        FlowExpr.Match(
          lowerExpr(scrutinee),
          cases.map(arm => MatchArm(arm.pattern, lowerExpr(arm.body))),
          defaultBranch.map(lowerExpr),
          requireUnitResult = true
        )
      case other =>
        lowerExpr(other)

    def isSugared(stmt: RawFlowSurfaceStmt): Boolean = stmt match
      case RawFlowSurfaceStmt.Bind(_, _, isMutableDecl, isReassign) => isMutableDecl || isReassign
      case RawFlowSurfaceStmt.While(_, _)                           => true

    def lowerCoreBind(stmt: RawFlowSurfaceStmt.Bind): FlowStmt =
      val lowered = if stmt.result == "_" then lowerExprAsStatement(stmt.expr) else lowerExpr(stmt.expr)
      if stmt.result == "_" then FlowStmt.Discard(lowered)
      else FlowStmt.Let(FlowBinding(stmt.result, lowered))

    def lowerSurfaceBlock(
        statements: List[RawFlowSurfaceStmt],
        mutableVars: List[String],
        exitExpr: => FlowExpr
    ): FlowRegion =
      statements match
        case Nil => FlowRegion(Nil, exitExpr)
        case RawFlowSurfaceStmt.Bind(result, expr, isMutableDecl, isReassign) :: tail =>
          if isMutableDecl && mutableVars.contains(result) then
            sys.error(s"Flow '${raw.name}' redeclares mutable variable '$result'")
          if isReassign && !mutableVars.contains(result) then
            sys.error(s"Flow '${raw.name}' reassigns '$result' without a preceding 'var' declaration")
          if !isReassign && !isMutableDecl && mutableVars.contains(result) then
            sys.error(s"Flow '${raw.name}' must use ':=' to update mutable variable '$result'")
          val nextMutableVars = if isMutableDecl then mutableVars :+ result else mutableVars
          val tailRegion = lowerSurfaceBlock(tail, nextMutableVars, exitExpr)
          (if result == "_" then FlowStmt.Discard(lowerExprAsStatement(expr))
           else FlowStmt.Let(FlowBinding(result, lowerExpr(expr)))) match
            case stmt => tailRegion.copy(statements = stmt :: tailRegion.statements)
        case RawFlowSurfaceStmt.While(cond, body) :: tail =>
          val carried = mutableVars.distinct
          val bodyRegion = lowerSurfaceBlock(body, carried, FlowExpr.Recur(carried.map(FlowExpr.Var.apply)))
          val exitRegion = lowerSurfaceBlock(tail, carried, exitExpr)
          val loopExpr = FlowExpr.Loop(
            carried.map(name => LoopBinding(name, FlowExpr.Var(name))),
            LoopBody(
              Nil,
              FlowExpr.IfThenElse(
                lowerExpr(cond),
                FlowExpr.Do(bodyRegion),
                FlowExpr.Do(exitRegion.copy(result = FlowExpr.Yield(exitRegion.result)))
              )
            )
          )
          FlowRegion(Nil, loopExpr)

    val statements =
      if raw.surfaceStatements.exists(isSugared) then
        val region =
          lowerSurfaceBlock(
            raw.surfaceStatements,
            Nil,
            if raw.output.tpe == FormosaType.Unit then FlowExpr.Literal(FlowLiteral.Unit)
            else FlowExpr.Var(raw.output.name)
          )
        if raw.output.tpe == FormosaType.Unit then List(FlowStmt.Discard(FlowExpr.Do(region)))
        else List(FlowStmt.Let(FlowBinding(raw.output.name, FlowExpr.Do(region))))
      else raw.surfaceStatements.collect { case bind: RawFlowSurfaceStmt.Bind => lowerCoreBind(bind) }

    Flow(raw.name, raw.inputs, raw.output, statements.toList, raw.tests, raw.declaredEffects)

  private def callIdFor(flowName: String, idx: Int, calleeName: String): CallId =
    CallId(s"$flowName#${idx + 1}:$calleeName")

  private def flowIdent[$: P]: P[String] =
    P(ident.filter(name => !flowOperatorKeywords.contains(name)))

  private def flowKeyword[$: P](keyword: String): P[Unit] =
    P(keyword ~ !CharIn("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_"))

  private def isMatchHeader(text: String): Boolean =
    text.endsWith(" match") && text.stripSuffix(" match").trim.nonEmpty

  private def boolLiteralExpr(value: Boolean): RawFlowExpr =
    RawFlowExpr.Literal(FlowLiteral.Bool(value))

  private def notExprFrom(inner: RawFlowExpr): RawFlowExpr =
    RawFlowExpr.IfThenElse(inner, boolLiteralExpr(false), boolLiteralExpr(true))

  private def andExprFrom(lhs: RawFlowExpr, rhs: RawFlowExpr): RawFlowExpr =
    RawFlowExpr.IfThenElse(lhs, rhs, boolLiteralExpr(false))

  private def orExprFrom(lhs: RawFlowExpr, rhs: RawFlowExpr): RawFlowExpr =
    RawFlowExpr.IfThenElse(lhs, boolLiteralExpr(true), rhs)

  private def callExpr[$: P]: P[RawFlowExpr] =
    P(flowIdent ~ ws.rep ~ exprList).map(RawFlowExpr.Call(_, _))

  private def varExpr[$: P]: P[RawFlowExpr] =
    P(flowIdent).map(RawFlowExpr.Var.apply)

  private def structLiteralFieldName[$: P]: P[String] =
    P(stringLiteral | ident)

  private def structLiteralField[$: P]: P[(String, RawFlowExpr)] =
    P(structLiteralFieldName ~ ws.rep ~ CharIn("=:") ~ ws.rep ~ flowExpr)

  private def loopBinding[$: P]: P[(String, RawFlowExpr)] =
    P(ident ~ ws.rep ~ "=" ~ ws.rep ~ flowExpr)

  private def structLiteralExpr[$: P]: P[RawFlowExpr] =
    P(
      "{" ~ ws.rep ~
        structLiteralField.rep(sep = ws.rep ~ "," ~ ws.rep).map(_.toList) ~
        ws.rep ~ "}"
    ).map(RawFlowExpr.StructLiteral.apply)

  /** Parses a source array literal. The concrete array type is inferred later from context or element values. */
  private def arrayLiteralExpr[$: P]: P[RawFlowExpr] =
    P(
      "[" ~ ws.rep ~
        (flowExpr ~ (ws.rep ~ "," ~ ws.rep ~ flowExpr).rep).?.map {
          case None            => Nil
          case Some((h, tail)) => h :: tail.toList
        } ~
        ws.rep ~ "]"
    ).map(RawFlowExpr.ArrayLiteral.apply)

  private def parenExpr[$: P]: P[RawFlowExpr] =
    P("(" ~ ws.rep ~ flowExpr ~ ws.rep ~ ")")

  private def primaryExpr[$: P]: P[RawFlowExpr] =
    P(
      callExpr |
        boolLiteral.map(RawFlowExpr.Literal.apply) |
        unitLiteral.map(RawFlowExpr.Literal.apply) |
        numberLiteral.map(RawFlowExpr.Literal.apply) |
        stringLiteral.map(s => RawFlowExpr.Literal(FlowLiteral.Str(s))) |
        structLiteralExpr |
        arrayLiteralExpr |
        parenExpr |
        varExpr
    )

  private def ifExpr[$: P]: P[RawFlowExpr] =
    P(
      "if" ~ ws.rep(1) ~ flowExpr ~ ws.rep(1) ~
        "then" ~ ws.rep(1) ~ flowExpr ~ ws.rep(1) ~
        "else" ~ ws.rep(1) ~ flowExpr
    ).map(RawFlowExpr.IfThenElse(_, _, _))

  private def caseLiteral[$: P]: P[FlowLiteral] =
    P(boolLiteral | numberLiteral | stringLiteral.map(FlowLiteral.Str.apply))

  private def yieldExpr[$: P]: P[RawFlowExpr] =
    P("yield" ~ ws.rep(1) ~ flowExpr).map(RawFlowExpr.Yield.apply)

  private def recurExpr[$: P]: P[RawFlowExpr] =
    P("recur" ~ ws.rep ~ exprList).map(RawFlowExpr.Recur.apply)

  /** Parses left-associative field access and zero-based indexing chains such as `state.items[0].x`. */
  private def postfixExpr[$: P]: P[RawFlowExpr] =
    P(
      primaryExpr ~ ((ws.rep ~ "." ~ ws.rep ~ ident).map(
        RawPostfix.Field.apply
      ) | (ws.rep ~ "[" ~ ws.rep ~ flowExpr ~ ws.rep ~ "]").map(RawPostfix.Index.apply)).rep
    )
      .map { case (base, postfixes) =>
        postfixes.foldLeft(base) {
          case (target, RawPostfix.Field(fieldName)) => RawFlowExpr.Field(target, fieldName)
          case (target, RawPostfix.Index(indexExpr)) => RawFlowExpr.Index(target, indexExpr)
        }
      }

  private def unaryExpr[$: P]: P[RawFlowExpr] =
    P((flowKeyword("not") ~/ ws.rep ~ unaryExpr).map(notExprFrom) | postfixExpr)

  private def andExpr[$: P]: P[RawFlowExpr] =
    P(unaryExpr ~ (ws.rep(1) ~ flowKeyword("and") ~ ws.rep(1) ~ unaryExpr).rep).map { case (head, tail) =>
      tail.foldLeft(head)(andExprFrom)
    }

  private def orExpr[$: P]: P[RawFlowExpr] =
    P(andExpr ~ (ws.rep(1) ~ flowKeyword("or") ~ ws.rep(1) ~ andExpr).rep).map { case (head, tail) =>
      tail.foldLeft(head)(orExprFrom)
    }

  private def flowExpr[$: P]: P[RawFlowExpr] =
    P(yieldExpr | recurExpr | ifExpr | orExpr)

  private def inlineFlowExpr[$: P]: P[RawFlowExpr] =
    P(flowExpr ~ End)

  private def inlineCaseLiteral[$: P]: P[FlowLiteral] =
    P(caseLiteral ~ End)

  private def loopHeaderExpr[$: P]: P[List[(String, RawFlowExpr)]] =
    P(
      "loop" ~ ws.rep ~ "(" ~ ws.rep ~
        loopBinding.rep(sep = ws.rep ~ "," ~ ws.rep).map(_.toList) ~
        ws.rep ~ ")" ~ ws.rep ~ ":" ~ End
    )

  private def callArg[$: P]: P[RawFlowExpr] =
    P((ident ~ ws.rep ~ "=" ~ ws.rep ~ flowExpr).map(_._2) | flowExpr)

  /** Parses a comma-separated list of flow expressions inside parens: `(a, 1, add(b, 2))` or `()`. */
  private def exprList[$: P]: P[List[RawFlowExpr]] =
    P(
      "(" ~ ws.rep ~
        (callArg ~ (ws.rep ~ "," ~ ws.rep ~ callArg).rep).?.map {
          case None            => Nil
          case Some((h, tail)) => h :: tail.toList
        } ~
        ws.rep ~ ")"
    )

  /** Parses `### Flow: Name(params) -> [name:]type`. */
  private def flowHeading[$: P]: P[(String, List[Port], Port)] =
    P(
      "###" ~ ws.rep(1) ~ "Flow:" ~ ws.rep(1) ~ ident ~ ws.rep ~
        portList ~ ws.rep ~ "->" ~ ws.rep ~ outputSpec ~
        CharsWhile(_ != '\n', 0) ~ nl
    ).map { case (name, inputs, (optOutName, tpe)) => (name, inputs, Port(optOutName.getOrElse(name), tpe)) }

  private def flowSectionText[$: P]: P[String] =
    CallableParserSupport.callableSectionText

  private def parseInlineFlowExpr(text: String): RawFlowExpr =
    parse(text, inlineFlowExpr(using _)) match
      case Parsed.Success(value, _) => value
      case failure: Parsed.Failure  => sys.error(failure.trace().longAggregateMsg)

  private def parseBareCallExpr(text: String): Option[RawFlowExpr.Call] =
    parse(text, inlineFlowExpr(using _)) match
      case Parsed.Success(call: RawFlowExpr.Call, _) => Some(call)
      case _                                        => None

  private def parseLoopBindings(text: String): List[(String, RawFlowExpr)] =
    parse(text, loopHeaderExpr(using _)) match
      case Parsed.Success(value, _) => value
      case failure: Parsed.Failure  => sys.error(failure.trace().longAggregateMsg)

  private def parseFlowBody(
      name: String,
      inputs: List[Port],
      output: Port,
      bodyText: String,
      declaredEffects: Option[EffectSet]
  ): RawFlow =
    val lines = bodyText.linesIterator.zipWithIndex.map { case (line, idx) => FlowLine(idx + 1, line) }.toVector

    def syntaxError(line: FlowLine, message: String): Nothing =
      sys.error(s"Flow '$name' line ${line.number}: $message")

    def statementStart(line: FlowLine): Boolean =
      line.content.nonEmpty && (line.content.startsWith("yield") || line.content.contains("="))

    def nextNonBlank(start: Int, stopIndentExclusive: Int): Option[Int] =
      var idx = start
      while idx < lines.length do
        val line = lines(idx)
        if line.content.isEmpty then idx += 1
        else if line.indent <= stopIndentExclusive then return None
        else return Some(idx)
      None

    def parseBlockExpr(currentIndent: Int, nextIdx: Int): (RawFlowExpr, Int) =
      nextNonBlank(nextIdx, currentIndent) match
        case Some(idx) =>
          val line = lines(idx)
          if line.content == "do:" then
            val (region, afterRegion) = parseDoRegion(idx + 1, line.indent)
            (RawFlowExpr.Do(region), afterRegion)
          else if line.content.startsWith("loop ") then parseLoopExpr(line.content, line.indent, idx + 1)
          else if line.content.startsWith("if ") then parseIfExpr(line.content, line.indent, idx + 1)
          else if isMatchHeader(line.content) then parseMatchExpr(line.content, line.indent, idx + 1)
          else if line.content.startsWith("yield") || line.content.startsWith("recur") then
            (parseInlineFlowExpr(line.content), idx + 1)
          else syntaxError(line, s"Expected an indented block expression after '=', found '${line.content}'")
        case None =>
          sys.error(s"Flow '$name' has an incomplete multiline expression")

    def parseExprFromRhs(rhs: String, currentIndent: Int, nextIdx: Int): (RawFlowExpr, Int) =
      val trimmed = rhs.trim
      if trimmed.isEmpty then parseBlockExpr(currentIndent, nextIdx)
      else if trimmed == "do:" then
        val (region, afterRegion) = parseDoRegion(nextIdx, currentIndent)
        (RawFlowExpr.Do(region), afterRegion)
      else if trimmed.startsWith("loop ") then parseLoopExpr(trimmed, currentIndent, nextIdx)
      else if trimmed.startsWith("if ") && !trimmed.contains(" else ") then parseIfExpr(trimmed, currentIndent, nextIdx)
      else if isMatchHeader(trimmed) then parseMatchExpr(trimmed, currentIndent, nextIdx)
      else (parseInlineFlowExpr(trimmed), nextIdx)

    def parseStandaloneExpr(line: FlowLine, nextIdx: Int): (RawFlowExpr, Int) =
      val content = line.content
      if content.startsWith("if ") && !content.contains(" else ") then parseIfExpr(content, line.indent, nextIdx)
      else if content.startsWith("loop ") then parseLoopExpr(content, line.indent, nextIdx)
      else if isMatchHeader(content) then parseMatchExpr(content, line.indent, nextIdx)
      else if content == "do:" then
        val (region, afterRegion) = parseDoRegion(nextIdx, line.indent)
        (RawFlowExpr.Do(region), afterRegion)
      else (parseInlineFlowExpr(content), nextIdx)

    def parseBranchExpr(header: String, currentIndent: Int, nextIdx: Int): (RawFlowExpr, Int) =
      val trimmed = header.trim
      if trimmed.isEmpty then parseBlockExpr(currentIndent, nextIdx)
      else if trimmed == "do:" then
        val (region, afterRegion) = parseDoRegion(nextIdx, currentIndent)
        (RawFlowExpr.Do(region), afterRegion)
      else if trimmed.startsWith("if ") && !trimmed.contains(" else ") then parseIfExpr(trimmed, currentIndent, nextIdx)
      else if trimmed.startsWith("loop ") then parseLoopExpr(trimmed, currentIndent, nextIdx)
      else if isMatchHeader(trimmed) then parseMatchExpr(trimmed, currentIndent, nextIdx)
      else (parseInlineFlowExpr(trimmed), nextIdx)

    def parseIfExpr(header: String, currentIndent: Int, nextIdx: Int): (RawFlowExpr, Int) =
      val thenMarker = " then"
      val thenIdx = header.indexOf(thenMarker)
      if thenIdx < 0 then sys.error(s"Flow '$name' has malformed if expression: '$header'")
      val condText = header.substring(2, thenIdx).trim
      if condText.isEmpty then sys.error(s"Flow '$name' has empty if condition")
      val condExpr = parseInlineFlowExpr(condText)
      val thenHeader = header.substring(thenIdx + thenMarker.length)
      val (thenExpr, afterThen) = parseBranchExpr(thenHeader, currentIndent, nextIdx)
      val elseLineIdx = nextNonBlank(afterThen, currentIndent - 1).getOrElse {
        sys.error(s"Flow '$name' if expression is missing else branch")
      }
      val elseLine = lines(elseLineIdx)
      if elseLine.indent != currentIndent || !elseLine.content.startsWith("else") then
        syntaxError(elseLine, "Expected else branch aligned with if")
      val elseHeader = elseLine.content.stripPrefix("else")
      val (elseExpr, afterElse) = parseBranchExpr(elseHeader, currentIndent, elseLineIdx + 1)
      (RawFlowExpr.IfThenElse(condExpr, thenExpr, elseExpr), afterElse)

    def parseCaseLiteral(text: String): FlowLiteral =
      parse(text, inlineCaseLiteral(using _)) match
        case Parsed.Success(value, _) => value
        case failure: Parsed.Failure  => sys.error(failure.trace().longAggregateMsg)

    def hasFollowingSibling(nextIdx: Int, siblingIndent: Int): Boolean =
      nextNonBlank(nextIdx, siblingIndent - 1).exists(lines(_).indent == siblingIndent)

    def parseMatchExpr(header: String, matchIndent: Int, nextIdx: Int): (RawFlowExpr, Int) =
      if !isMatchHeader(header) then sys.error(s"Flow '$name' has malformed match expression: '$header'")
      val scrutineeText = header.stripSuffix(" match").trim
      val scrutineeExpr = parseInlineFlowExpr(scrutineeText)
      val bodyStart = nextNonBlank(nextIdx, matchIndent).getOrElse {
        sys.error(s"Flow '$name' has an empty match body")
      }
      val bodyIndent = lines(bodyStart).indent
      var idx = bodyStart
      var cases = List.empty[RawMatchArm]
      var defaultBranch: Option[RawFlowExpr] = None
      while idx < lines.length do
        val line = lines(idx)
        if line.content.isEmpty then idx += 1
        else if line.indent < bodyIndent then
          if cases.isEmpty then sys.error(s"Flow '$name' match expression requires at least one case")
          return (RawFlowExpr.Match(scrutineeExpr, cases, defaultBranch), idx)
        else if line.indent != bodyIndent then
          syntaxError(line, s"Unexpected indentation in match body: '${line.text}'")
        else if line.content.startsWith("case ") then
          if defaultBranch.nonEmpty then syntaxError(line, "Default branch must be the last match arm")
          val rest = line.content.stripPrefix("case").trim
          val colonIdx = rest.indexOf(':')
          if colonIdx < 0 then syntaxError(line, s"Malformed case arm: '${line.content}'")
          val patternText = rest.substring(0, colonIdx).trim
          if patternText.isEmpty then syntaxError(line, "Case pattern is empty")
          val bodyHeader = rest.substring(colonIdx + 1)
          val (bodyExpr, afterBody) = parseBranchExpr(bodyHeader, line.indent, idx + 1)
          cases = cases :+ RawMatchArm(parseCaseLiteral(patternText), bodyExpr)
          idx = afterBody
        else if line.content.startsWith("default") then
          if defaultBranch.nonEmpty then syntaxError(line, "Match expression may define at most one default branch")
          val rest = line.content.stripPrefix("default")
          if !rest.startsWith(":") then syntaxError(line, s"Malformed default arm: '${line.content}'")
          val bodyHeader = rest.stripPrefix(":")
          val (bodyExpr, afterBody) = parseBranchExpr(bodyHeader, line.indent, idx + 1)
          defaultBranch = Some(bodyExpr)
          idx = afterBody
        else syntaxError(line, s"Expected case/default arm in match body, found '${line.content}'")
      if cases.isEmpty then sys.error(s"Flow '$name' match expression requires at least one case")
      (RawFlowExpr.Match(scrutineeExpr, cases, defaultBranch), idx)

    def parseAssignment(line: FlowLine, nextIdx: Int): (RawFlowSurfaceStmt.Bind, Int) =
      val eq = line.content.indexOf('=')
      if eq < 0 then syntaxError(line, s"Expected assignment, found '${line.content}'")
      val target = line.content.substring(0, eq).trim
      val rhs = line.content.substring(eq + 1)
      if target.isEmpty then syntaxError(line, "Assignment target is empty")
      val (expr, afterExpr) = parseExprFromRhs(rhs, line.indent, nextIdx)
      (RawFlowSurfaceStmt.Bind(target, expr), afterExpr)

    def parseMutableDecl(line: FlowLine, nextIdx: Int): (RawFlowSurfaceStmt.Bind, Int) =
      val prefix = "var "
      val rest = line.content.stripPrefix(prefix)
      val eq = rest.indexOf('=')
      if eq < 0 then syntaxError(line, s"Expected mutable declaration, found '${line.content}'")
      val target = rest.substring(0, eq).trim
      val rhs = rest.substring(eq + 1)
      if target.isEmpty then syntaxError(line, "Mutable declaration target is empty")
      val (expr, afterExpr) = parseExprFromRhs(rhs, line.indent, nextIdx)
      (RawFlowSurfaceStmt.Bind(target, expr, isMutableDecl = true), afterExpr)

    def parseReassignment(line: FlowLine, nextIdx: Int): (RawFlowSurfaceStmt.Bind, Int) =
      val idx = line.content.indexOf(":=")
      if idx < 0 then syntaxError(line, s"Expected reassignment, found '${line.content}'")
      val target = line.content.substring(0, idx).trim
      val rhs = line.content.substring(idx + 2)
      if target.isEmpty then syntaxError(line, "Reassignment target is empty")
      val (expr, afterExpr) = parseExprFromRhs(rhs, line.indent, nextIdx)
      (RawFlowSurfaceStmt.Bind(target, expr, isReassign = true), afterExpr)

    def parseRegionStmt(line: FlowLine, nextIdx: Int): (RawFlowStmt, Int) =
      val eq = line.content.indexOf('=')
      if eq < 0 then syntaxError(line, s"Expected assignment or yield, found '${line.content}'")
      val target = line.content.substring(0, eq).trim
      val rhs = line.content.substring(eq + 1)
      val (expr, afterExpr) = parseExprFromRhs(rhs, line.indent, nextIdx)
      if target == "_" then (RawFlowStmt.Discard(expr), afterExpr)
      else if target.isEmpty then syntaxError(line, "Assignment target is empty")
      else (RawFlowStmt.Let(target, expr), afterExpr)

    def parseYield(line: FlowLine, nextIdx: Int): (RawFlowExpr, Int) =
      val rhs = line.content.stripPrefix("yield")
      parseExprFromRhs(rhs, line.indent, nextIdx)

    def parseDoRegion(startIdx: Int, doIndent: Int): (RawFlowRegion, Int) =
      val bodyStart = nextNonBlank(startIdx, doIndent).getOrElse {
        sys.error(s"Flow '$name' has an empty do: region")
      }
      val bodyIndent = lines(bodyStart).indent
      var idx = bodyStart
      var statements = List.empty[RawFlowStmt]
      var resultExpr: Option[RawFlowExpr] = None
      while idx < lines.length && resultExpr.isEmpty do
        val line = lines(idx)
        if line.content.isEmpty then idx += 1
        else if line.indent < bodyIndent then syntaxError(line, "Expected yield before leaving do: region")
        else if line.indent != bodyIndent then
          syntaxError(line, s"Unexpected indentation in do: region: '${line.text}'")
        else if line.content.startsWith("yield") then
          val (expr, afterYield) = parseYield(line, idx + 1)
          resultExpr = Some(expr)
          idx = afterYield
        else if parseBareCallExpr(line.content).nonEmpty then
          val (expr, afterExpr) = parseStandaloneExpr(line, idx + 1)
          if hasFollowingSibling(afterExpr, bodyIndent) then
            statements = statements :+ RawFlowStmt.Discard(expr)
            idx = afterExpr
          else
            resultExpr = Some(expr)
            idx = afterExpr
        else if isMatchHeader(line.content) then
          val (expr, afterExpr) = parseStandaloneExpr(line, idx + 1)
          if hasFollowingSibling(afterExpr, bodyIndent) then
            statements = statements :+ RawFlowStmt.Discard(expr)
            idx = afterExpr
          else
            resultExpr = Some(expr)
            idx = afterExpr
        else if line.content.contains("=") && !line.content.startsWith("if ") && !line.content.startsWith("loop ") then
          val (stmt, afterStmt) = parseRegionStmt(line, idx + 1)
          statements = statements :+ stmt
          idx = afterStmt
        else
          val (expr, afterExpr) = parseStandaloneExpr(line, idx + 1)
          resultExpr = Some(expr)
          idx = afterExpr

      val result = resultExpr.getOrElse(sys.error(s"Flow '$name' do: region is missing a final expression"))
      while idx < lines.length && lines(idx).content.isEmpty do idx += 1
      (RawFlowRegion(statements, result), idx)

    def parseLoopExpr(header: String, loopIndent: Int, nextIdx: Int): (RawFlowExpr, Int) =
      val bindings = parseLoopBindings(header)
      val bodyStart = nextNonBlank(nextIdx, loopIndent).getOrElse {
        sys.error(s"Flow '$name' has an empty loop body")
      }
      val bodyIndent = lines(bodyStart).indent
      var idx = bodyStart
      var statements = List.empty[RawFlowStmt]
      var resultExpr: Option[RawFlowExpr] = None
      while idx < lines.length && resultExpr.isEmpty do
        val line = lines(idx)
        if line.content.isEmpty then idx += 1
        else if line.indent < bodyIndent then syntaxError(line, "Loop body is missing a final expression")
        else if line.indent != bodyIndent then syntaxError(line, s"Unexpected indentation in loop body: '${line.text}'")
        else if parseBareCallExpr(line.content).nonEmpty then
          val (expr, afterExpr) = parseStandaloneExpr(line, idx + 1)
          if hasFollowingSibling(afterExpr, bodyIndent) then
            statements = statements :+ RawFlowStmt.Discard(expr)
            idx = afterExpr
          else
            resultExpr = Some(expr)
            idx = afterExpr
        else if isMatchHeader(line.content) then
          val (expr, afterExpr) = parseStandaloneExpr(line, idx + 1)
          if hasFollowingSibling(afterExpr, bodyIndent) then
            statements = statements :+ RawFlowStmt.Discard(expr)
            idx = afterExpr
          else
            resultExpr = Some(expr)
            idx = afterExpr
        else if line.content.contains("=") && !line.content.startsWith("if ") && !line.content.startsWith("loop ") then
          val (stmt, afterStmt) = parseRegionStmt(line, idx + 1)
          statements = statements :+ stmt
          idx = afterStmt
        else
          val (expr, afterExpr) = parseStandaloneExpr(line, idx + 1)
          resultExpr = Some(expr)
          idx = afterExpr

      val result = resultExpr.getOrElse(sys.error(s"Flow '$name' loop body is missing a final expression"))
      while idx < lines.length && lines(idx).content.isEmpty do idx += 1
      (RawFlowExpr.Loop(bindings, RawFlowRegion(statements, result)), idx)

    def parseWhile(line: FlowLine, nextIdx: Int): (RawFlowSurfaceStmt.While, Int) =
      val suffix = line.content.stripPrefix("while").trim
      if !suffix.endsWith(":") then syntaxError(line, s"Malformed while statement: '${line.content}'")
      val condText = suffix.dropRight(1).trim
      if condText.isEmpty then syntaxError(line, "While condition is empty")
      val condExpr = parseInlineFlowExpr(condText)
      val bodyStart = nextNonBlank(nextIdx, line.indent).getOrElse {
        sys.error(s"Flow '$name' has an empty while body")
      }
      val bodyIndent = lines(bodyStart).indent
      val (body, afterBody) = parseSurfaceStatements(bodyStart, bodyIndent)
      (RawFlowSurfaceStmt.While(condExpr, body), afterBody)

    def parseSurfaceStatements(startIdx: Int, indent: Int): (List[RawFlowSurfaceStmt], Int) =
      var idx = startIdx
      var statements = List.empty[RawFlowSurfaceStmt]
      while idx < lines.length do
        val line = lines(idx)
        if line.content.isEmpty then idx += 1
        else if line.indent < indent then return (statements, idx)
        else if line.indent != indent then syntaxError(line, s"Unexpected indentation: '${line.text}'")
        else if line.content.startsWith("yield") then
          if indent == 0 then syntaxError(line, "Top-level flow bodies cannot use yield")
          else return (statements, idx)
        else if line.content.startsWith("while ") then
          val (stmt, afterStmt) = parseWhile(line, idx + 1)
          statements = statements :+ stmt
          idx = afterStmt
        else if parseBareCallExpr(line.content).nonEmpty then
          val (expr, afterExpr) = parseStandaloneExpr(line, idx + 1)
          statements = statements :+ RawFlowSurfaceStmt.Bind("_", expr)
          idx = afterExpr
        else if isMatchHeader(line.content) then
          val (expr, afterExpr) = parseStandaloneExpr(line, idx + 1)
          statements = statements :+ RawFlowSurfaceStmt.Bind("_", expr)
          idx = afterExpr
        else if line.content.startsWith("var ") then
          val (stmt, afterStmt) = parseMutableDecl(line, idx + 1)
          statements = statements :+ stmt
          idx = afterStmt
        else if line.content.contains(":=") then
          val (stmt, afterStmt) = parseReassignment(line, idx + 1)
          statements = statements :+ stmt
          idx = afterStmt
        else if statementStart(line) then
          val (stmt, afterStmt) = parseAssignment(line, idx + 1)
          statements = statements :+ stmt
          idx = afterStmt
        else if indent == 0 then
          if statements.nonEmpty then
            syntaxError(line, s"Unexpected content after flow statements started: '${line.content}'")
          else idx += 1
        else return (statements, idx)
      (statements, idx)

    val (surfaceStatements, _) = parseSurfaceStatements(0, 0)
    RawFlow(name, inputs, output, surfaceStatements, Nil, declaredEffects)

  private[lang] def parseTestStatements(ownerName: String, bodyText: String): List[FlowStmt] =
    if bodyText.trim.isEmpty then Nil
    else
      val raw = parseFlowBody(
        ownerName,
        Nil,
        Port("_", FormosaType.Unit),
        if bodyText.endsWith("\n") then bodyText else bodyText + "\n",
        None
      )
      toFlowSource(raw).statements

  private[lang] def parseTestExpr(ownerName: String, text: String): FlowExpr =
    val statements = parseTestStatements(ownerName, s"__test_expr__ = $text\n")
    statements match
      case List(FlowStmt.Let(FlowBinding("__test_expr__", expr))) => expr
      case other =>
        sys.error(s"Could not parse test expression '$text' in '$ownerName': got $other")

  private sealed trait RawPostfix

  private final case class FlowLine(number: Int, text: String):
    val indent: Int = text.takeWhile(c => c == ' ' || c == '\t').foldLeft(0) {
      case (acc, ' ')  => acc + 1
      case (acc, '\t') => acc + 2
      case (acc, _)    => acc
    }
    private val stripped: String = text.dropWhile(c => c == ' ' || c == '\t')
    val content: String =
      val withoutBullet =
        if stripped.startsWith("- ") then stripped.drop(2)
        else if stripped == "-" then ""
        else stripped
      withoutBullet.trim

  private object RawPostfix:
    final case class Field(name: String) extends RawPostfix
    final case class Index(expr: RawFlowExpr) extends RawPostfix
