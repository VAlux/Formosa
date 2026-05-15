package lang.parser

import lang.model.flow.Flow.CallableTest
import lang.model.test.{TestAssertion, TestCompareOp, TestStmt}

/** Parses the `#### Tests` section that may appear at the bottom of a `### Block`, `### Builtin`, `### Effect:` or
  * `### Flow:` definition. Each test is a `##### name` heading followed by a body of statements (parsed via
  * [[FlowParser]]) and `expect …` assertion lines.
  */
private[lang] object TestParser:

  /** Splits a callable's section text into a description and a list of named test cases. The `allowTests` flag
    * raises an explicit error for callables that may never declare tests (e.g. effect blocks).
    */
  def parseCallableSection(
      ownerKind: String,
      ownerName: String,
      sectionText: String,
      allowTests: Boolean
  ): (String, List[CallableTest]) =
    rejectLegacyExamples(sectionText, ownerKind, ownerName)
    splitOnTestsHeading(sectionText) match
      case None =>
        (normalizeDescription(sectionText), Nil)
      case Some((descText, testsText)) =>
        if !allowTests then sys.error(s"$ownerKind '$ownerName' cannot define #### Tests in V1")
        (normalizeDescription(descText), parseTests(s"$ownerKind '$ownerName'", testsText))

  /** Flow-specific variant: the body is *not* description text but a code body that must be returned verbatim. */
  def parseFlowSection(flowName: String, sectionText: String): (String, List[CallableTest]) =
    rejectLegacyExamples(sectionText, "Flow", flowName)
    splitOnTestsHeading(sectionText) match
      case None                          => (sectionText, Nil)
      case Some((bodyText, testsText))   => (bodyText, parseTests(s"Flow '$flowName'", testsText))

  private def normalizeDescription(text: String): String =
    text.linesIterator.map(_.trim).filter(_.nonEmpty).mkString(" ").trim

  private def rejectLegacyExamples(sectionText: String, ownerKind: String, ownerName: String): Unit =
    sectionText.linesIterator.zipWithIndex.collectFirst {
      case (line, idx) if line.trim.startsWith("#### Examples") =>
        sys.error(
          s"$ownerKind '$ownerName' line ${idx + 1}: #### Examples has been removed. Use #### Tests with named ##### cases."
        )
    }

  private def splitOnTestsHeading(sectionText: String): Option[(String, String)] =
    val lines = sectionText.linesIterator.toVector
    lines.indexWhere(_.trim.startsWith("#### Tests")) match
      case -1 => None
      case idx =>
        Some((lines.take(idx).mkString("", "\n", if idx > 0 then "\n" else ""), lines.drop(idx + 1).mkString("\n")))

  /** Walks the `#### Tests` block top-down, grouping `##### name`-prefixed bodies into [[CallableTest]] entries. */
  private def parseTests(ownerName: String, testsText: String): List[CallableTest] =
    val lines = testsText.linesIterator.toVector
    val tests = collection.mutable.ListBuffer.empty[CallableTest]
    var idx = skipBlankLines(lines, 0)
    if idx >= lines.length then sys.error(s"$ownerName has an empty #### Tests section")

    while idx < lines.length do
      idx = skipBlankLines(lines, idx)
      if idx < lines.length then
        val header = lines(idx).trim
        if !header.startsWith("#####") then
          sys.error(s"$ownerName has malformed test heading '${lines(idx).trim}'. Expected '##### <name>'")
        val testName = header.stripPrefix("#####").trim
        if testName.isEmpty then sys.error(s"$ownerName has a test case with an empty name")
        val (bodyLines, after) = takeUntilNextTest(lines, idx + 1)
        tests += CallableTest(testName, parseTestBody(ownerName, testName, bodyLines.mkString("\n")))
        idx = after

    tests.toList

  private def skipBlankLines(lines: Vector[String], from: Int): Int =
    var i = from
    while i < lines.length && lines(i).trim.isEmpty do i += 1
    i

  private def takeUntilNextTest(lines: Vector[String], from: Int): (List[String], Int) =
    val collected = collection.mutable.ArrayBuffer.empty[String]
    var i = from
    while i < lines.length && !lines(i).trim.startsWith("#####") do
      collected += lines(i)
      i += 1
    (collected.toList, i)

  /** Splits a test body into flow statements (handed to [[FlowParser.parseTestStatements]]) and `expect …`
    * assertions, in source order.
    */
  private def parseTestBody(ownerName: String, testName: String, bodyText: String): List[TestStmt] =
    val lines = bodyText.linesIterator.toVector
    val statements = collection.mutable.ListBuffer.empty[TestStmt]
    val chunk = collection.mutable.ArrayBuffer.empty[String]

    def flushChunk(): Unit =
      if chunk.exists(_.trim.nonEmpty) then
        FlowParser
          .parseTestStatements(s"$ownerName::$testName", chunk.mkString("\n"))
          .foreach(stmt => statements += TestStmt.Flow(stmt))
      chunk.clear()

    var idx = 0
    while idx < lines.length do
      val line = lines(idx)
      val trimmed = line.trim
      if trimmed.startsWith("expect ") && ParserKit.indentWidth(line) == 0 then
        flushChunk()
        val nextNonBlank = lines.drop(idx + 1).find(_.trim.nonEmpty)
        if nextNonBlank.exists(ParserKit.indentWidth(_) > 0) then
          sys.error(s"$ownerName test '$testName' does not support indented blocks under expect statements")
        statements += parseExpect(ownerName, testName, line)
      else chunk += line
      idx += 1

    flushChunk()
    statements.toList

  private def parseExpect(ownerName: String, testName: String, line: String): TestStmt.Expect =
    val source = line.trim
    val exprText = source.stripPrefix("expect").trim
    if exprText.isEmpty then sys.error(s"$ownerName test '$testName' has an empty expect statement")

    val assertion = ExpectSplitter.split(exprText) match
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
