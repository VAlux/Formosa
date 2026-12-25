package lang.parser

import lang.model.test.{TestAssertion, TestCompareOp, TestStmt}

private[parser] object TestParser:
  /** Splits a test body into flow statements (handed to [[FlowParser.parseTestStatements]]) and `expect …`
    * assertions, in source order.
    */
  def parseTestBody(ownerName: String, testName: String, lines: Vector[String]): List[TestStmt] =
    val statements = collection.mutable.ListBuffer.empty[TestStmt]
    val chunk = collection.mutable.ArrayBuffer.empty[String]

    var mutableVars = List.empty[String]
    var idx = 0
    def flushChunk(): Unit =
      if chunk.exists(_.trim.nonEmpty) then
        FlowSyntaxError.offset(idx - chunk.size) {
          val (parsed, declared) =
            FlowParser.parseTestStatements(s"$ownerName::$testName", chunk.mkString("\n"), mutableVars)
          mutableVars = declared
          statements ++= parsed.map(TestStmt.Flow(_))
        }
      chunk.clear()

    while idx < lines.length do
      val line = lines(idx)
      val trimmed = line.trim
      if trimmed.startsWith("expect ") && ParserKit.indentWidth(line) == 0 then
        flushChunk()
        val next = lines.indexWhere(_.trim.nonEmpty, idx + 1)
        if next >= 0 && ParserKit.indentWidth(lines(next)) > 0 then
          throw FlowSyntaxError(next + 1, "Unexpected indentation after expect")
        statements += FlowSyntaxError.offset(idx)(parseExpect(ownerName, testName, line))
      else chunk += line
      idx += 1

    flushChunk()
    statements.toList

  private def parseExpect(ownerName: String, testName: String, line: String): TestStmt.Expect =
    val source = line.trim.replaceAll(s"${ParserKit.lineBreak}+", " ")
    val exprText = line.trim.stripPrefix("expect").trim
    if exprText.isEmpty then sys.error(s"$ownerName test '$testName' has an empty expect statement")

    val comparison = if ExpectSplitter.isLogical(exprText) then None else ExpectSplitter.split(exprText)
    val assertion = comparison match
      case Some(ExpectSplit(lhsText, op, rhsText)) =>
        if lhsText.isEmpty || rhsText.isEmpty then
          sys.error(s"$ownerName test '$testName' has malformed expect comparison: '$source'")
        TestAssertion.Compare(
          FlowParser.parseTestExpr(ownerName, lhsText),
          op,
          FlowParser.parseTestExpr(ownerName, rhsText)
        )
      case None =>
        TestAssertion.Bool(FlowParser.parseTestExpr(ownerName, exprText))

    TestStmt.Expect(assertion, source)

  /** First non-nested comparison operator found in `expect <expr>`, if any. */
  private case class ExpectSplit(lhs: String, op: TestCompareOp, rhs: String)

  /** Tiny scanner that walks `input` once looking for the first comparison operator (`==`, `!=`, `<=`, `>=`, `<`,
    * `>`) that sits outside string literals and bracket/brace/paren nesting. Comparison operators inside JSON-like
    * struct literals, parenthesised sub-expressions or string contents are deliberately ignored.
    */
  private object ExpectSplitter:
    private val word = "\"(?:[^\"\\\\]|\\\\.)*\"|[A-Za-z0-9_]+|[()\\[\\]{}]".r

    /** Whether the top level is a conditional or joins operands with `and` or `or`, which bind looser than a
      * comparison. The branches of a conditional on the right of a comparison belong to that operand.
      */
    def isLogical(input: String): Boolean =
      var depth = 0
      val top = word.findAllIn(input).filter { token =>
        if "([{".contains(token) then depth += 1
        else if ")]}".contains(token) then depth -= 1
        depth == 0
      }.toList
      top.headOption.exists(t => t == "if" || t == "not") ||
        top.takeWhile(_ != "if").exists(t => t == "and" || t == "or")

    def split(input: String): Option[ExpectSplit] =
      var depth = 0
      var inString = false
      var escape = false
      var idx = 0
      while idx < input.length do
        val ch = input.charAt(idx)
        if inString then
          if escape then escape = false
          else if ch == '\\' then escape = true
          else if ch == '"' then inString = false
          idx += 1
        else
          ch match
            case '"' =>
              inString = true; idx += 1
            case '(' | '[' | '{' =>
              depth += 1; idx += 1
            case ')' | ']' | '}' =>
              depth -= 1; idx += 1
            case '=' | '!' | '<' | '>' if depth == 0 =>
              opAt(input, idx) match
                case Some((op, width)) =>
                  return Some(ExpectSplit(input.substring(0, idx).trim, op, input.substring(idx + width).trim))
                case None => idx += 1
            case _ => idx += 1
      None

    private def opAt(input: String, idx: Int): Option[(TestCompareOp, Int)] =
      def matches(token: String): Boolean =
        idx + token.length <= input.length && input.substring(idx, idx + token.length) == token
      if matches("==") then Some(TestCompareOp.Eq -> 2)
      else if matches("!=") then Some(TestCompareOp.Neq -> 2)
      else if matches("<=") then Some(TestCompareOp.Lte -> 2)
      else if matches(">=") then Some(TestCompareOp.Gte -> 2)
      else if matches("<") then Some(TestCompareOp.Lt -> 1)
      else if matches(">") then Some(TestCompareOp.Gt -> 1)
      else None
