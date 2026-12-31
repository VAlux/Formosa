package lang.parser

import lang.model.test.{TestAssertion, TestCompareOp, TestStmt}

private[parser] object TestParser:
  /** Splits a test body into flow statements (handed to [[FlowParser.parseTestStatements]]) and `expect …`
    * assertions, in source order. `sourceAt` gives the position of a line of the body.
    */
  def parseTestBody(
      ownerName: String,
      testName: String,
      lines: Vector[String],
      sourceAt: Int => Option[lang.SourceRef]
  ): List[TestStmt] =
    val statements = collection.mutable.ListBuffer.empty[TestStmt]
    val chunk = collection.mutable.ArrayBuffer.empty[String]

    var mutableVars = List.empty[String]
    var idx = 0
    def flushChunk(): Unit =
      if chunk.exists(_.trim.nonEmpty) then
        val first = idx - chunk.size
        FlowSyntaxError.offset(first) {
          val (parsed, declared) =
            val text = chunk.mkString("\n")
            FlowParser.parseTestStatements(s"$ownerName::$testName", text, mutableVars, i => sourceAt(first + i))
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
        statements += FlowSyntaxError.offset(idx)(parseExpect(ownerName, testName, line, i => sourceAt(idx + i)))
      else chunk += line
      idx += 1

    flushChunk()
    statements.toList

  private def parseExpect(
      ownerName: String,
      testName: String,
      line: String,
      sourceAt: Int => Option[lang.SourceRef]
  ): TestStmt.Expect =
    val source = line.trim.replaceAll(s"${ParserKit.lineBreak}+", " ")
    val exprText = line.trim.stripPrefix("expect").trim
    if exprText.isEmpty then sys.error(s"$ownerName test '$testName' has an empty expect statement")

    // The brackets of a literal such as `list<int>[1]` aren't comparisons.
    val code = "\\blist<[\\w.<>\\[\\]:, ]*?>(?=\\[)".r
      .replaceAllIn(ParserKit.maskStrings(exprText).getOrElse(exprText), m => "_" * m.matched.length)
    val comparison = if ExpectSplitter.isLogical(code) then None else ExpectSplitter.split(exprText, code)
    val assertion = comparison match
      case Some(ExpectSplit(lhsText, op, rhsText)) =>
        if lhsText.isEmpty || rhsText.isEmpty then
          sys.error(s"$ownerName test '$testName' has malformed expect comparison: '$source'")
        val before = ParserKit.lineBreaks(line) - ParserKit.lineBreaks(rhsText)
        TestAssertion.Compare(
          FlowParser.parseTestExpr(ownerName, lhsText, sourceAt),
          op,
          FlowParser.parseTestExpr(ownerName, rhsText, i => sourceAt(before + i))
        )
      case None =>
        TestAssertion.Bool(FlowParser.parseTestExpr(ownerName, exprText, sourceAt))

    TestStmt.Expect(assertion, source)

  /** First non-nested comparison operator found in `expect <expr>`, if any. */
  private case class ExpectSplit(lhs: String, op: TestCompareOp, rhs: String)

  /** Tiny scanner that walks `code`, which is `input` with masked strings, once looking for the first comparison operator (`==`, `!=`, `<=`, `>=`, `<`,
    * `>`) that sits outside string literals and bracket/brace/paren nesting. Comparison operators inside JSON-like
    * struct literals, parenthesised sub-expressions or string contents are deliberately ignored.
    */
  private object ExpectSplitter:
    private val word = "\"+|[A-Za-z0-9_]+|[()\\[\\]{}]".r

    /** Whether the top level is a conditional or joins operands with `and` or `or`, which bind looser than a
      * comparison. The branches of a conditional on the right of a comparison belong to that operand.
      */
    def isLogical(code: String): Boolean =
      var depth = 0
      val top = word.findAllIn(code).filter { token =>
        if "([{".contains(token) then depth += 1
        else if ")]}".contains(token) then depth -= 1
        depth == 0
      }.toList
      top.headOption.exists(t => t == "if" || t == "not") ||
        top.takeWhile(_ != "if").exists(t => t == "and" || t == "or")

    def split(input: String, code: String): Option[ExpectSplit] =
      var depth = 0
      var idx = 0
      while idx < code.length do
        code.charAt(idx) match
          case '(' | '[' | '{' =>
            depth += 1; idx += 1
          case ')' | ']' | '}' =>
            depth -= 1; idx += 1
          case '=' | '!' | '<' | '>' if depth == 0 =>
            opAt(code, idx) match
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
