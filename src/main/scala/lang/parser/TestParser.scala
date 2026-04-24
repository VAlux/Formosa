package lang.parser

import lang.*
import lang.model.flow.Flow.CallableTest
import lang.model.test.{TestAssertion, TestCompareOp, TestStmt}

private[lang] object TestParser:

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

  private def normalizeDescription(text: String): String =
    text.linesIterator.map(_.trim).filter(_.nonEmpty).mkString(" ").trim

  def parseFlowSection(flowName: String, sectionText: String): (String, List[CallableTest]) =
    rejectLegacyExamples(sectionText, "Flow", flowName)
    splitOnTestsHeading(sectionText) match
      case None => (sectionText, Nil)
      case Some((bodyText, testsText)) =>
        (bodyText, parseTests(s"Flow '$flowName'", testsText))

  private def rejectLegacyExamples(sectionText: String, ownerKind: String, ownerName: String): Unit =
    sectionText.linesIterator.zipWithIndex.collectFirst {
      case (line, idx) if line.trim.startsWith("#### Examples") =>
        sys.error(
          s"$ownerKind '$ownerName' line ${idx + 1}: #### Examples has been removed. Use #### Tests with named ##### cases."
        )
    }
    ()

  private def splitOnTestsHeading(sectionText: String): Option[(String, String)] =
    val lines = sectionText.linesIterator.toVector
    lines.indexWhere(_.trim.startsWith("#### Tests")) match
      case -1 => None
      case idx =>
        Some((lines.take(idx).mkString("", "\n", if idx > 0 then "\n" else ""), lines.drop(idx + 1).mkString("\n")))

  private def parseTests(ownerName: String, testsText: String): List[CallableTest] =
    val lines = testsText.linesIterator.toVector
    var idx = 0
    val tests = collection.mutable.ListBuffer.empty[CallableTest]

    while idx < lines.length && lines(idx).trim.isEmpty do idx += 1
    if idx >= lines.length then sys.error(s"$ownerName has an empty #### Tests section")

    while idx < lines.length do
      while idx < lines.length && lines(idx).trim.isEmpty do idx += 1
      if idx >= lines.length then ()
      else
        val header = lines(idx).trim
        if !header.startsWith("#####") then
          sys.error(s"$ownerName has malformed test heading '${lines(idx).trim}'. Expected '##### <name>'")
        val testName = header.stripPrefix("#####").trim
        if testName.isEmpty then sys.error(s"$ownerName has a test case with an empty name")
        idx += 1
        val bodyLines = collection.mutable.ArrayBuffer.empty[String]
        while idx < lines.length && !lines(idx).trim.startsWith("#####") do
          bodyLines += lines(idx)
          idx += 1
        val testStatements = parseTestBody(ownerName, testName, bodyLines.mkString("\n"))
        tests += CallableTest(testName, testStatements)
    tests.toList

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
      if trimmed.startsWith("expect ") && indentWidth(line) == 0 then
        flushChunk()
        val nextNonBlank = lines.drop(idx + 1).find(_.trim.nonEmpty)
        if nextNonBlank.exists(indentWidth(_) > 0) then
          sys.error(s"$ownerName test '$testName' does not support indented blocks under expect statements")
        statements += parseExpect(ownerName, testName, line)
      else chunk += line
      idx += 1

    flushChunk()
    statements.toList

  private def indentWidth(line: String): Int =
    line.takeWhile(c => c == ' ' || c == '\t').foldLeft(0) {
      case (acc, ' ')  => acc + 1
      case (acc, '\t') => acc + 2
      case (acc, _)    => acc
    }

  private def parseExpect(ownerName: String, testName: String, line: String): TestStmt.Expect =
    val source = line.trim
    val exprText = source.stripPrefix("expect").trim
    if exprText.isEmpty then sys.error(s"$ownerName test '$testName' has an empty expect statement")

    def splitOnCompare(input: String): Option[(String, TestCompareOp, String)] =
      var depth = 0
      var inString = false
      var escape = false
      var result: Option[(String, TestCompareOp, String)] = None
      var idx = 0
      while idx < input.length && result.isEmpty do
        val ch = input.charAt(idx)
        if inString then
          if escape then escape = false
          else if ch == '\\' then escape = true
          else if ch == '"' then inString = false
        else
          ch match
            case '"'             => inString = true
            case '(' | '[' | '{' => depth += 1
            case ')' | ']' | '}' => depth -= 1
            case '=' | '!' | '<' | '>' if depth == 0 =>
              def matches(op: String): Boolean =
                idx + op.length <= input.length && input.substring(idx, idx + op.length) == op
              val found =
                if matches("==") then Some(TestCompareOp.Eq, 2)
                else if matches("!=") then Some(TestCompareOp.Neq, 2)
                else if matches("<=") then Some(TestCompareOp.Lte, 2)
                else if matches(">=") then Some(TestCompareOp.Gte, 2)
                else if matches("<") then Some(TestCompareOp.Lt, 1)
                else if matches(">") then Some(TestCompareOp.Gt, 1)
                else None
              found.foreach { case (op, width) =>
                val lhs = input.substring(0, idx).trim
                val rhs = input.substring(idx + width).trim
                if lhs.isEmpty || rhs.isEmpty then
                  sys.error(s"$ownerName test '$testName' has malformed expect comparison: '$source'")
                result = Some((lhs, op, rhs))
              }
            case _ =>
          ()
        idx += 1
      result

    val assertion =
      splitOnCompare(exprText) match
        case Some((lhsText, op, rhsText)) =>
          val lhs = FlowParser.parseTestExpr(ownerName, lhsText)
          val rhs = FlowParser.parseTestExpr(ownerName, rhsText)
          TestAssertion.Compare(lhs, op, rhs)
        case None =>
          TestAssertion.Bool(FlowParser.parseTestExpr(ownerName, exprText))

    TestStmt.Expect(assertion, source)
