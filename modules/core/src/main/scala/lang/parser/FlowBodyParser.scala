package lang.parser

import fastparse.*
import lang.model.{EffectSet, FormosaType, Port}
import lang.model.flow.{FlowLiteral, LoopSource, NodeInfo}

/** Indent-based reader that turns a flow's raw text body into a list of [[RawFlowSurfaceStmt]].
  *
  * The reader walks `lines` once. At each step it inspects the leading keyword (or assignment operator) to dispatch
  * to a parser for a single statement — assignment, mutable declaration, reassignment, `while`, `for`, or a discarded
  * call/match. Multi-line expressions (`do:`, `loop ... :`, `if ... then` without inline `else`, scrutinee `match`)
  * are delegated to dedicated helpers that consume their indented bodies before returning the index of the next
  * line at the outer indent.
  *
  * The class is stateless apart from `lines` and the flow name (used in diagnostics); every helper returns the next
  * index instead of mutating state, which keeps the control flow easy to follow despite the imperative `while`
  * loops.
  */
private[parser] final class FlowBodyParser(
    name: String,
    lines: Vector[FlowLine],
    sourceAt: Int => Option[lang.SourceRef]
):

  private def parseAll(): List[RawFlowSurfaceStmt] =
    val (statements, _) = parseSurfaceStatements(0, 0)
    statements

  // ───── error reporting & line helpers ──────────────────────────────────────

  private def syntaxError(line: FlowLine, message: String): Nothing =
    throw FlowSyntaxError(line.number, message)

  /** Returns the index of the next non-blank line whose indent exceeds `stopIndentExclusive`, or [[None]] when the
    * indent shrinks below that threshold first.
    */
  private def nextNonBlank(start: Int, stopIndentExclusive: Int): Option[Int] =
    var idx = start
    while idx < lines.length do
      val line = lines(idx)
      if line.content.isEmpty then idx += 1
      else if line.indent <= stopIndentExclusive then return None
      else return Some(idx)
    None

  private def hasFollowingSibling(nextIdx: Int, siblingIndent: Int): Boolean =
    nextNonBlank(nextIdx, siblingIndent - 1).exists(lines(_).indent == siblingIndent)

  private def statementStart(line: FlowLine): Boolean =
    line.content.nonEmpty && (line.content.startsWith("yield") || line.content.contains("="))

  // ───── inline parsing via FlowExpressionGrammar ────────────────────────────

  private def parseInlineFlowExpr(text: String, lineIdx: Int): RawFlowExpr =
    val lines = sourceLines(text, lineIdx)
    parse(text, FlowExpressionGrammar(lines).inlineFlowExpr(using _)) match
      case Parsed.Success(value, _) => located(value, lines)
      case failure: Parsed.Failure  => syntaxError(failure, text, lineIdx)

  /** The line without the contents of its strings, for finding keywords and separators. Positions stay the same. */
  private def code(text: String): String = ParserKit.maskStrings(text).getOrElse(text)

  /** Physical lines between the start of the joined line and the start of `text` in it. */
  private def linesBefore(text: String, lineIdx: Int): Int =
    val content = lines(lineIdx).content
    ParserKit.lineBreaks(content.take(content.indexOf(text)))

  private def syntaxError(failure: Parsed.Failure, text: String, lineIdx: Int): Nothing =
    // Alternatives backtrack to an opening bracket, so locate the furthest position that any rule reached.
    var furthest = failure.index
    val reach = new fastparse.internal.Instrument:
      def beforeParse(parser: String, index: Int): Unit = furthest = furthest.max(index)
      def afterParse(parser: String, index: Int, success: Boolean): Unit = ()
    parse(text, FlowExpressionGrammar(SourceLines.none).inlineFlowExpr(using _), instrument = reach)
    val offset = linesBefore(text, lineIdx) + ParserKit.lineBreaks(text.take(furthest))
    val message = failure.trace().longAggregateMsg.replace("\\u000b", " ").replace(ParserKit.lineBreak, ' ')
    throw FlowSyntaxError(lines(lineIdx).number + offset, message)

  /** Details of a node that starts on the given line. */
  private def info(lineIdx: Int): NodeInfo = NodeInfo(sourceAt(lineIdx))

  private def sourceLines(text: String, lineIdx: Int): SourceLines =
    val first = lineIdx + linesBefore(text, lineIdx)
    val starts = 0 :: text.indices.filter(text(_) == ParserKit.lineBreak).map(_ + 1).toList
    SourceLines(starts.zipWithIndex.flatMap((start, i) => sourceAt(first + i).map(start -> _)))

  /** Only expressions with these nodes are wrapped, because fingerprints of raw flows include the wrapper. */
  private def located(expr: RawFlowExpr, lines: SourceLines): RawFlowExpr =
    var checked = false
    lang.TypeDependencies.visit(expr) {
      case _: RawFlowExpr.Binary | _: RawFlowExpr.Negate | _: RawFlowExpr.StructUpdate | _: RawFlowExpr.Index |
          _: RawFlowExpr.Format | _: RawFlowExpr.ArrayLiteral | _: RawFlowExpr.Method =>
        checked = true
    }
    if !checked || lines.isEmpty then expr else RawFlowExpr.Located(expr, lines)

  /** `name = value`, as opposed to an expression that contains `=` in a comparison, label or string. */
  private val assignmentStart =
    """(?s)[A-Za-z0-9_]+[ \t]*(:[ \t]*[A-Za-z_\[(][A-Za-z0-9_<>.:, \t\[\]()-]*)?=(?!=).*""".r

  private def isAssignment(text: String): Boolean = assignmentStart.matches(text)

  /** Whether the line is a call such as `printLine(text)` or `terminal.printLine(text)`. */
  private def isBareCall(text: String): Boolean =
    parse(text, FlowExpressionGrammar(SourceLines.none).inlineFlowExpr(using _)) match
      case Parsed.Success(_: RawFlowExpr.Call, _)                              => true
      case Parsed.Success(RawFlowExpr.Method(RawFlowExpr.Var(_), _, _, _), _) => true
      case _                                                                   => false

  /** A statement with a prefix has to be a call to a module, because the result of a list function would be lost. */
  private def asStatement(expr: RawFlowExpr): RawFlowExpr = expr match
    case RawFlowExpr.Located(inner, lines) => RawFlowExpr.Located(asStatement(inner), lines)
    case RawFlowExpr.Method(RawFlowExpr.Var(module), name, args, _) =>
      RawFlowExpr.Call(s"$module.$name", args)(using expr.info)
    case other => other

  private def parseLoopBindings(text: String, lineIdx: Int): List[(String, RawFlowExpr)] =
    val lines = sourceLines(text, lineIdx)
    parse(text, FlowExpressionGrammar(lines).loopHeaderExpr(using _)) match
      case Parsed.Success(value, _) => 
        value.map {
          case (name, RawFlowExpr.Ascribed(expr, tpe)) => name -> RawFlowExpr.Ascribed(located(expr, lines), tpe)
          case (name, expr)                            => name -> located(expr, lines)
        }
      case failure: Parsed.Failure  => syntaxError(failure, text, lineIdx)

  /** Reads the left side of a binding, and gives the value the type written there. */
  private def typed(line: FlowLine, target: String): (String, RawFlowExpr => RawFlowExpr) =
    if !target.contains(':') then target -> identity
    else
      parse(target, FlowExpressionGrammar(SourceLines.none).inlineBindingTarget(using _)) match
        case Parsed.Success(("_", Some(_)), _)    => syntaxError(line, "'_' can't have a type")
        case Parsed.Success((name, Some(tpe)), _) => name -> (RawFlowExpr.Ascribed(_, tpe))
        case _ =>
          val name = target.takeWhile(_ != ':').trim
          syntaxError(line, s"Expected a type after '$name:', found '${target.dropWhile(_ != ':').drop(1).trim}'")

  private def parseCaseLiteral(text: String): FlowLiteral =
    parse(text, FlowExpressionGrammar(SourceLines.none).inlineCaseLiteral(using _)) match
      case Parsed.Success(value, _) => value
      case failure: Parsed.Failure  => sys.error(failure.trace().longAggregateMsg)

  // ───── expression dispatchers ──────────────────────────────────────────────

  /** Resolves an RHS that may be on the same line as the `=` (inline) or span multiple indented lines (block form).
    */
  private def parseExpr(rhs: String, currentIndent: Int, nextIdx: Int): (RawFlowExpr, Int) =
    val trimmed = rhs.trim
    if trimmed.isEmpty then parseBlockExpr(currentIndent, nextIdx)
    else if trimmed == "do:" then parseDoBlock(nextIdx, currentIndent)
    else if trimmed.startsWith("loop ") then parseLoopExpr(trimmed, currentIndent, nextIdx)
    else if trimmed.startsWith("if ") && !code(trimmed).contains(" else ") then parseIfExpr(trimmed, currentIndent, nextIdx)
    else if isMatchHeader(trimmed) then parseMatchExpr(trimmed, currentIndent, nextIdx)
    else (parseInlineFlowExpr(trimmed, nextIdx - 1), nextIdx)

  private def parseDoBlock(nextIdx: Int, currentIndent: Int): (RawFlowExpr, Int) =
    val (region, after) = parseDoRegion(nextIdx, currentIndent)
    (RawFlowExpr.Do(region)(using info(nextIdx - 1)), after)

  /** Used after a bare `=` ends the line — the actual expression lives on the next indented line(s). */
  private def parseBlockExpr(currentIndent: Int, nextIdx: Int): (RawFlowExpr, Int) =
    nextNonBlank(nextIdx, currentIndent) match
      case Some(idx) =>
        val line = lines(idx)
        if line.content == "do:" then
          val (region, after) = parseDoRegion(idx + 1, line.indent)
          (RawFlowExpr.Do(region)(using info(idx)), after)
        else if line.content.startsWith("loop ") then parseLoopExpr(line.content, line.indent, idx + 1)
        else if line.content.startsWith("if ") then parseIfExpr(line.content, line.indent, idx + 1)
        else if isMatchHeader(line.content) then parseMatchExpr(line.content, line.indent, idx + 1)
        else if List("yield", "recur", "{", "[").exists(line.content.startsWith(_)) then
          (parseInlineFlowExpr(line.content, idx), idx + 1)
        else syntaxError(line, s"Expected an indented block expression after '=', found '${line.content}'")
      case None => sys.error(s"Flow '$name' has an incomplete multiline expression")

  /** Used for statement positions where the line *is* the expression (no `=`). */
  private def parseStandaloneExpr(line: FlowLine, nextIdx: Int): (RawFlowExpr, Int) =
    val content = line.content
    if content.startsWith("if ") && !code(content).contains(" else ") then parseIfExpr(content, line.indent, nextIdx)
    else if content.startsWith("loop ") then parseLoopExpr(content, line.indent, nextIdx)
    else if isMatchHeader(content) then parseMatchExpr(content, line.indent, nextIdx)
    else if content == "do:" then parseDoBlock(nextIdx, line.indent)
    else (parseInlineFlowExpr(content, nextIdx - 1), nextIdx)

  // ───── if / match / loop / while expressions ───────────────────────────────

  private def parseIfExpr(header: String, currentIndent: Int, nextIdx: Int): (RawFlowExpr, Int) =
    val thenMarker = " then"
    val thenIdx = code(header).indexOf(thenMarker)
    if thenIdx < 0 then sys.error(s"Flow '$name' has malformed if expression: '$header'")
    val condText = header.substring(2, thenIdx).trim
    if condText.isEmpty then sys.error(s"Flow '$name' has empty if condition")
    val condExpr = parseInlineFlowExpr(condText, nextIdx - 1)
    val (thenExpr, afterThen) = parseExpr(header.substring(thenIdx + thenMarker.length), currentIndent, nextIdx)
    val elseLineIdx = nextNonBlank(afterThen, currentIndent - 1).getOrElse {
      sys.error(s"Flow '$name' if expression is missing else branch")
    }
    val elseLine = lines(elseLineIdx)
    if elseLine.indent != currentIndent || !elseLine.content.startsWith("else") then
      syntaxError(elseLine, "Expected else branch aligned with if")
    val (elseExpr, afterElse) = parseExpr(elseLine.content.stripPrefix("else"), currentIndent, elseLineIdx + 1)
    (RawFlowExpr.IfThenElse(condExpr, thenExpr, elseExpr)(using info(nextIdx - 1)), afterElse)

  private def parseMatchExpr(header: String, matchIndent: Int, nextIdx: Int): (RawFlowExpr, Int) =
    if !isMatchHeader(header) then sys.error(s"Flow '$name' has malformed match expression: '$header'")
    val scrutineeExpr = parseInlineFlowExpr(header.stripSuffix(" match").trim, nextIdx - 1)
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
        return (RawFlowExpr.Match(scrutineeExpr, cases, defaultBranch)(using info(nextIdx - 1)), idx)
      else if line.indent != bodyIndent then
        syntaxError(line, s"Unexpected indentation in match body: '${line.text}'")
      else if line.content.startsWith("case ") then
        if defaultBranch.nonEmpty then syntaxError(line, "Default branch must be the last match arm")
        val (arm, after) = parseCaseArm(line, idx + 1)
        val located = arm.pattern match
          case FlowLiteral.Pattern(name, false, _) =>
            arm.copy(pattern = FlowLiteral.Pattern(name, false, sourceAt(nextIdx - 1)))(using arm.info)
          case _ => arm
        cases = cases :+ located
        idx = after
      else if line.content.startsWith("default") then
        if defaultBranch.nonEmpty then syntaxError(line, "Match expression may define at most one default branch")
        val (branch, after) = parseDefaultArm(line, idx + 1)
        defaultBranch = Some(branch)
        idx = after
      else syntaxError(line, s"Expected case/default arm in match body, found '${line.content}'")

    if cases.isEmpty then sys.error(s"Flow '$name' match expression requires at least one case")
    (RawFlowExpr.Match(scrutineeExpr, cases, defaultBranch)(using info(nextIdx - 1)), idx)

  private def parseCaseArm(line: FlowLine, nextIdx: Int): (RawMatchArm, Int) =
    val rest = line.content.stripPrefix("case").trim
    val colonIdx = code(rest).indexOf(':')
    if colonIdx < 0 then syntaxError(line, s"Malformed case arm: '${line.content}'")
    val patternText = rest.substring(0, colonIdx).trim
    if patternText.isEmpty then syntaxError(line, "Case pattern is empty")
    val (bodyExpr, after) = parseExpr(rest.substring(colonIdx + 1), line.indent, nextIdx)
    (RawMatchArm(parseCaseLiteral(patternText), bodyExpr)(using info(nextIdx - 1)), after)

  private def parseDefaultArm(line: FlowLine, nextIdx: Int): (RawFlowExpr, Int) =
    val rest = line.content.stripPrefix("default")
    if !rest.startsWith(":") then syntaxError(line, s"Malformed default arm: '${line.content}'")
    parseExpr(rest.stripPrefix(":"), line.indent, nextIdx)

  private def parseLoopExpr(header: String, loopIndent: Int, nextIdx: Int): (RawFlowExpr, Int) =
    val bindings = parseLoopBindings(header, nextIdx - 1)
    val (region, after) = parseRegionBody(
      nextIdx = nextIdx,
      enclosingIndent = loopIndent,
      missingBodyError = s"Flow '$name' has an empty loop body",
      missingResultError = s"Flow '$name' loop body is missing a final expression",
      missingResultBeforeOuter = line => syntaxError(line, "Loop body is missing a final expression"),
      stripYieldKeyword = false
    )
    (RawFlowExpr.Loop(bindings, region)(using info(nextIdx - 1)), after)

  private def parseDoRegion(startIdx: Int, doIndent: Int): (RawFlowRegion, Int) =
    parseRegionBody(
      nextIdx = startIdx,
      enclosingIndent = doIndent,
      missingBodyError = s"Flow '$name' has an empty do: region",
      missingResultError = s"Flow '$name' do: region is missing a final expression",
      missingResultBeforeOuter = line => syntaxError(line, "Expected yield before leaving do: region"),
      stripYieldKeyword = true
    )

  /** Shared core for do/loop regions. Both kinds:
    *   - start a body inside their own indent,
    *   - accept assignments / discarded calls / matches as intermediate statements,
    *   - terminate at the first expression line whose value becomes the region's result.
    *
    * `stripYieldKeyword` differs between the two: do-regions treat a final `yield <e>` line as sugar for "this
    * region's result is `<e>`", while loop bodies keep `yield`/`recur` as real expressions because the loop carries
    * the [[FlowExpr.Yield]]/[[FlowExpr.Recur]] node as control-flow.
    */
  private def parseRegionBody(
      nextIdx: Int,
      enclosingIndent: Int,
      missingBodyError: => String,
      missingResultError: => String,
      missingResultBeforeOuter: FlowLine => Nothing,
      stripYieldKeyword: Boolean
  ): (RawFlowRegion, Int) =
    val bodyStart = nextNonBlank(nextIdx, enclosingIndent).getOrElse(sys.error(missingBodyError))
    val bodyIndent = lines(bodyStart).indent
    var idx = bodyStart
    var statements = List.empty[RawFlowStmt]
    var resultExpr: Option[RawFlowExpr] = None

    while idx < lines.length && resultExpr.isEmpty do
      val line = lines(idx)
      if line.content.isEmpty then idx += 1
      else if line.indent < bodyIndent then missingResultBeforeOuter(line)
      else if line.indent != bodyIndent then
        syntaxError(line, s"Unexpected indentation in region body: '${line.text}'")
      else if stripYieldKeyword && line.content.startsWith("yield") then
        val (expr, after) = parseYield(line, idx + 1)
        resultExpr = Some(expr)
        idx = after
      else if isForStatement(line.content) then
        val (stmt, after) = parseFor(line, idx + 1)
        statements = statements :+ regionStatement(line)(stmt)
        idx = after
      else if isIfStatement(line.content) then
        val (stmt, after) = parseIfStatement(line, line.content, idx + 1)
        statements = statements :+ regionStatement(line)(stmt)
        idx = after
      else if isBareCall(line.content) || isMatchHeader(line.content) then
        val (expr, after) = parseStandaloneExpr(line, idx + 1)
        if hasFollowingSibling(after, bodyIndent) then
          statements = statements :+ RawFlowStmt.Discard(asStatement(expr))(using info(idx))
          idx = after
        else
          resultExpr = Some(expr)
          idx = after
      else if isAssignment(line.content) then
        val (stmt, after) = parseRegionStmt(line, idx + 1)
        statements = statements :+ stmt
        idx = after
      else
        val (expr, after) = parseStandaloneExpr(line, idx + 1)
        resultExpr = Some(expr)
        idx = after

    val result = resultExpr.getOrElse(sys.error(missingResultError))
    while idx < lines.length && lines(idx).content.isEmpty do idx += 1
    (RawFlowRegion(statements, result), idx)

  private def isForStatement(text: String): Boolean =
    text.startsWith("for ") && (text.endsWith(":") || text.matches("(?s)for\\s+\\w+\\s+in\\s.*"))

  /** `if condition:` starts a statement. An `if` expression has a `then` outside brackets. */
  private def isIfStatement(text: String): Boolean =
    text.startsWith("if ") && text.endsWith(":") && {
      var depth = 0
      val outside = "[A-Za-z0-9_]+|[()\\[\\]{}]".r.findAllIn(code(text)).filter { token =>
        if "([{".contains(token) then depth += 1
        else if ")]}".contains(token) then depth -= 1
        depth == 0
      }
      !outside.contains("then")
    }

  private def parseIfStatement(line: FlowLine, header: String, nextIdx: Int): (RawFlowSurfaceStmt.If, Int) =
    val condText = header.stripPrefix("if ").dropRight(1).trim
    if condText.isEmpty then syntaxError(line, "If condition is empty")
    val cond = parseInlineFlowExpr(condText, nextIdx - 1)

    def block(start: Int, name: String): (List[RawFlowSurfaceStmt], Int) =
      val first = nextNonBlank(start, line.indent).getOrElse(syntaxError(line, s"Expected an indented $name branch"))
      val (body, after) = parseSurfaceStatements(first, lines(first).indent)
      nextNonBlank(after, line.indent).foreach { idx =>
        syntaxError(lines(idx), "An 'if' statement cannot use 'yield'. Use 'if ... then ... else' for a value")
      }
      (body, after)

    val (yes, afterYes) = block(nextIdx, "if")
    nextNonBlank(afterYes, line.indent - 1).filter(lines(_).indent == line.indent) match
      case Some(idx) if lines(idx).content == "else:" =>
        val (no, after) = block(idx + 1, "else")
        (RawFlowSurfaceStmt.If(cond, yes, no)(using info(nextIdx - 1)), after)
      case Some(idx) if lines(idx).content.startsWith("else ") && isIfStatement(lines(idx).content.drop(5).trim) =>
        val (nested, after) = parseIfStatement(lines(idx), lines(idx).content.drop(5).trim, idx + 1)
        (RawFlowSurfaceStmt.If(cond, yes, List(nested))(using info(nextIdx - 1)), after)
      case _ => (RawFlowSurfaceStmt.If(cond, yes, Nil)(using info(nextIdx - 1)), afterYes)

  /** Statements that are also valid inside `do:` and `loop`, which have no mutable variables. */
  private def regionStatement(line: FlowLine)(stmt: RawFlowSurfaceStmt): RawFlowStmt =
    given NodeInfo = stmt.info
    stmt match
      case RawFlowSurfaceStmt.Bind("_", expr, false, false, _)  => RawFlowStmt.Discard(expr)
      case RawFlowSurfaceStmt.Bind(name, expr, false, false, _) => RawFlowStmt.Let(name, expr)
      case RawFlowSurfaceStmt.If(cond, yes, no) =>
        RawFlowStmt.If(cond, yes.map(regionStatement(line)), no.map(regionStatement(line)))
      case RawFlowSurfaceStmt.For(name, over, body, source) =>
        RawFlowStmt.For(name, over, body.map(regionStatement(line)), source)
      case _ => syntaxError(line, "'var', ':=' and 'while' cannot be used inside do: or loop")

  private def parseWhile(line: FlowLine, nextIdx: Int): (RawFlowSurfaceStmt.While, Int) =
    val suffix = line.content.stripPrefix("while").trim
    if !suffix.endsWith(":") then syntaxError(line, s"Malformed while statement: '${line.content}'")
    val condText = suffix.dropRight(1).trim
    if condText.isEmpty then syntaxError(line, "While condition is empty")
    val condExpr = parseInlineFlowExpr(condText, nextIdx - 1)
    val bodyStart = nextNonBlank(nextIdx, line.indent).getOrElse(sys.error(s"Flow '$name' has an empty while body"))
    val (body, after) = parseSurfaceStatements(bodyStart, lines(bodyStart).indent)
    (RawFlowSurfaceStmt.While(condExpr, body)(using info(nextIdx - 1)), after)

  /** `for x in low..high:` counts from `low` up to, but not including, `high`. `for x in xs:` goes through items. */
  private def parseFor(line: FlowLine, nextIdx: Int): (RawFlowSurfaceStmt.For, Int) =
    val text = line.content
    if !text.endsWith(":") then syntaxError(line, "Expected ':' at the end of the 'for' line")
    def malformed(): Nothing = syntaxError(line, "Expected a range such as 'for x in 0..10:' or a list such as 'for x in items:'")
    val header = "(?s)for\\s+([A-Za-z_][A-Za-z0-9_]*)\\s+in\\s+(?=\\S)".r.findPrefixMatchOf(text).getOrElse(malformed())
    val dots = code(text).indexOf("..", header.end)
    def part(start: Int, end: Int): RawFlowExpr =
      val source = text.substring(start, end).trim
      if source.isEmpty then malformed()
      parseInlineFlowExpr(source, nextIdx - 1)
    val end = text.length - 1
    val over =
      if dots < 0 then LoopSource.Items(part(header.end, end))
      else LoopSource.Range(part(header.end, dots), part(dots + 2, end))
    val bodyStart = nextNonBlank(nextIdx, line.indent).getOrElse(syntaxError(line, "Expected an indented 'for' body"))
    val (body, after) = parseSurfaceStatements(bodyStart, lines(bodyStart).indent)
    nextNonBlank(after, line.indent).foreach { idx => syntaxError(lines(idx), "A 'for' statement cannot use 'yield'") }
    (RawFlowSurfaceStmt.For(header.group(1), over, body, sourceAt(nextIdx - 1))(using info(nextIdx - 1)), after)

  // ───── statement parsers ───────────────────────────────────────────────────

  private def parseYield(line: FlowLine, nextIdx: Int): (RawFlowExpr, Int) =
    parseExpr(line.content.stripPrefix("yield"), line.indent, nextIdx)

  private def parseAssignment(line: FlowLine, nextIdx: Int): (RawFlowSurfaceStmt.Bind, Int) =
    val (target, rhs) = splitAssignment(line, '=', "Assignment")
    val (name, ascribe) = typed(line, target)
    val (expr, after) = parseExpr(rhs, line.indent, nextIdx)
    (RawFlowSurfaceStmt.Bind(name, ascribe(expr), source = sourceAt(nextIdx - 1))(using info(nextIdx - 1)), after)

  private def parseMutableDecl(line: FlowLine, nextIdx: Int): (RawFlowSurfaceStmt.Bind, Int) =
    val rest = line.content.stripPrefix("var ")
    val eq = rest.indexOf('=')
    if eq < 0 then syntaxError(line, s"Expected mutable declaration, found '${line.content}'")
    val target = rest.substring(0, eq).trim
    if target.isEmpty then syntaxError(line, "Mutable declaration target is empty")
    val (name, ascribe) = typed(line, target)
    val (expr, after) = parseExpr(rest.substring(eq + 1), line.indent, nextIdx)
    (RawFlowSurfaceStmt.Bind(name, ascribe(expr), isMutableDecl = true)(using info(nextIdx - 1)), after)

  private def parseReassignment(line: FlowLine, nextIdx: Int): (RawFlowSurfaceStmt.Bind, Int) =
    val idx = line.content.indexOf(":=")
    if idx < 0 then syntaxError(line, s"Expected reassignment, found '${line.content}'")
    val target = line.content.substring(0, idx).trim
    if target.isEmpty then syntaxError(line, "Reassignment target is empty")
    val (expr, after) = parseExpr(line.content.substring(idx + 2), line.indent, nextIdx)
    val details = info(nextIdx - 1)
    (RawFlowSurfaceStmt.Bind(target, expr, isReassign = true, source = details.source)(using details), after)

  /** Statement inside a do/loop region: assignment or discard (`_ = expr`). */
  private def parseRegionStmt(line: FlowLine, nextIdx: Int): (RawFlowStmt, Int) =
    val eq = line.content.indexOf('=')
    if eq < 0 then syntaxError(line, s"Expected assignment or yield, found '${line.content}'")
    val (target, ascribe) = typed(line, line.content.substring(0, eq).trim)
    val (expr, after) = parseExpr(line.content.substring(eq + 1), line.indent, nextIdx)
    if target == "_" then (RawFlowStmt.Discard(expr)(using info(nextIdx - 1)), after)
    else if target.isEmpty then syntaxError(line, "Assignment target is empty")
    else (RawFlowStmt.Let(target, ascribe(expr))(using info(nextIdx - 1)), after)

  private def splitAssignment(line: FlowLine, separator: Char, label: String): (String, String) =
    val eq = line.content.indexOf(separator)
    if eq < 0 then syntaxError(line, s"Expected ${label.toLowerCase}, found '${line.content}'")
    val target = line.content.substring(0, eq).trim
    val rhs = line.content.substring(eq + 1)
    if target.isEmpty then syntaxError(line, s"$label target is empty")
    if rhs.startsWith("=") then syntaxError(line, "The result of this comparison is not used")
    (target, rhs)

  /** Top-level loop over flow surface statements at a fixed `indent`. Each branch advances `idx` past whatever it
    * consumed and appends to `statements`.
    */
  private def parseSurfaceStatements(startIdx: Int, indent: Int): (List[RawFlowSurfaceStmt], Int) =
    var idx = startIdx
    var statements = List.empty[RawFlowSurfaceStmt]

    while idx < lines.length do
      val line = lines(idx)
      if line.content.isEmpty then idx += 1
      else if line.indent < indent then return (statements, idx)
      else if line.indent != indent then syntaxError(line, s"Unexpected indentation: '${line.text}'")
      else
        try
          if line.content.startsWith("yield") then
            if indent == 0 then syntaxError(line, "Top-level flow bodies cannot use yield")
            else return (statements, idx)
          else if line.content.startsWith("while ") then
            val (stmt, after) = parseWhile(line, idx + 1)
            statements = statements :+ stmt
            idx = after
          else if isForStatement(line.content) then
            val (stmt, after) = parseFor(line, idx + 1)
            statements = statements :+ stmt
            idx = after
          else if isIfStatement(line.content) then
            val (stmt, after) = parseIfStatement(line, line.content, idx + 1)
            statements = statements :+ stmt
            idx = after
          else if isBareCall(line.content) || isMatchHeader(line.content) then
            val (expr, after) = parseStandaloneExpr(line, idx + 1)
            statements = statements :+ RawFlowSurfaceStmt.Bind("_", asStatement(expr))(using info(idx))
            idx = after
          else if line.content.startsWith("var ") then
            val (stmt, after) = parseMutableDecl(line, idx + 1)
            statements = statements :+ stmt
            idx = after
          else if code(line.content).contains(":=") then
            val (stmt, after) = parseReassignment(line, idx + 1)
            statements = statements :+ stmt
            idx = after
          else if statementStart(line) then
            val (stmt, after) = parseAssignment(line, idx + 1)
            statements = statements :+ stmt
            idx = after
          else syntaxError(line, s"Unexpected flow statement '${line.content}'")
        catch
          case error: FlowSyntaxError => throw error
          case error: RuntimeException => syntaxError(line, error.getMessage)

    (statements, idx)

  private def isMatchHeader(text: String): Boolean =
    text.endsWith(" match") && text.stripSuffix(" match").trim.nonEmpty

private[parser] object FlowBodyParser:

  /** Convenience constructor for one-shot use from the [[FlowParser]] front-end and from test helpers. */
  def parse(
      name: String,
      inputs: List[Port],
      output: Port,
      bodyText: String,
      declaredEffects: Option[EffectSet],
      sourceAt: Int => Option[lang.SourceRef] = _ => None
  ): RawFlow =
    val lines = bodyText.linesIterator.zipWithIndex.map { case (line, idx) => FlowLine(idx + 1, line) }.toVector
    var previous = -2
    lines.iterator.filter(_.content.nonEmpty).foreach { line =>
      if line.content.startsWith("- ") then
        throw FlowSyntaxError(line.number, "Remove the list bullet before the statement")
      if line.indent % 2 != 0 || line.indent > previous + 2 then
        throw FlowSyntaxError(line.number, "Expected two spaces per indentation level")
      previous = line.indent
    }
    val statements = new FlowBodyParser(name, lines, sourceAt).parseAll()
    RawFlow(name, inputs, output, statements, Nil, declaredEffects)
