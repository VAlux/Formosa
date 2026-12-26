package lang.compiler

import lang.*
import _root_.backend.go.FormosaGoTypeMapping.quoteGoString
import lang.model.flow.Flow.{CallableTest, FlowBinding, OrderedBinding, StructDef}
import lang.model.flow.{FlowExpr, FlowLiteral, FlowOperator, FlowStmt, OrderedFlow}
import lang.model.test.{TestAssertion, TestCompareOp, TestStmt}
import lang.model.{BlockDef, BuiltinDef, FormosaType, GeneratedCallableDef, OrderedAtom, OrderedStmt}
import _root_.backend.go.source.GoSourceTemplateEngine

import scala.collection.mutable.ListBuffer

/** Emits Go test harnesses for callable-local tests. */
object TestHarnessGenerator:
  def renderPackageTests(
      packageName: String,
      examples: List[(String, CallableTest)],
      blocks: Map[String, BlockDef],
      flows: Map[String, OrderedFlow],
      callableName: String => String
  ): String =
    val rendered = examples.zipWithIndex.map { case ((owner, test), index) =>
      // Exported tests are pinned in released bundles, so their output stays unchanged.
      renderTestFunction(owner, test, index, Map.empty, blocks, Map.empty, Map.empty, flows, callableName, showValues = false)
    }
    val body = rendered.zipWithIndex.map { (test, index) =>
      s"""func TestFormosa$index(t *testing.T) {
         |  failed := 0
         |  ${test.lines.mkString("\n  ")}
         |  if failed != 0 { t.Fail() }
         |}""".stripMargin
    }.mkString("\n\n")
    GoSourceTemplateEngine.renderGoFile(Set("testing", "fmt") ++ rendered.flatMap(_.imports), body, packageName)

  /** With `reportFailures`, runtime failures name their source line. The package then needs the failure runtime from
    * `GoRuntimeLibrary`.
    */
  def renderCallableTests(
      callableName: String,
      tests: List[CallableTest],
      blockDefs: Map[String, BlockDef],
      builtinDefs: Map[String, BuiltinDef],
      generatedDefs: Map[String, GeneratedCallableDef],
      allFlows: Map[String, OrderedFlow],
      structs: List[StructDef],
      reportFailures: Boolean = false
  ): String =
    val structMap = structs.map(s => s.name -> s).toMap
    val renderedTests = tests.zipWithIndex.map { case (test, idx) =>
      renderTestFunction(callableName, test, idx + 1, structMap, blockDefs, builtinDefs, generatedDefs, allFlows,
        reportFailures = reportFailures)
    }
    val imports = Set("fmt", "os", "strings") ++ renderedTests.flatMap(_.imports)
    val testFns = showFunction + "\n\n" + renderedTests.zipWithIndex
      .map { case (rendered, idx) =>
        val fnName = s"__formosa_test_${_root_.backend.go.FormosaGoTypeMapping.sanitizeName(callableName)}_${idx + 1}"
        s"""|func $fnName() int {
            |  failed := 0
            |  ${rendered.lines.mkString("\n  ")}
            |  return failed
            |}""".stripMargin
      }
      .mkString("\n\n")
    val runners = renderedTests.indices
      .map(idx => s"failed += __formosa_test_${_root_.backend.go.FormosaGoTypeMapping.sanitizeName(callableName)}_${idx + 1}()")
      .mkString("\n  ")
    val recovery = if reportFailures then "defer __formosa_recover()\n  " else ""
    GoSourceTemplateEngine.renderGoFile(
      imports,
      s"""|$testFns
          |
          |func main() {
          |  ${recovery}failed := 0
          |  $runners
          |  if failed != 0 {
          |    os.Exit(1)
          |  }
          |  fmt.Print("OK")
          |}""".stripMargin
    )

  private def foldLiteral(expr: FlowExpr): Option[FlowLiteral] = expr match
    case FlowExpr.Literal(value)          => Some(value)
    case FlowExpr.Negate(arg, _)          => foldLiteral(arg).flatMap(FlowOperator.negate)
    case FlowExpr.Binary(op, left, right, _) =>
      for a <- foldLiteral(left); b <- foldLiteral(right); result <- FlowOperator.fold(op, a, b) yield result
    case _ => None

  private val ShowLimit = 2000

  private val showFunction: String =
    s"""|func __formosa_show(parts ...string) string {
        |  text := []rune(strings.Join(parts, ""))
        |  if len(text) > $ShowLimit {
        |    return fmt.Sprintf("%s... (%d more characters)", string(text[:$ShowLimit]), len(text)-$ShowLimit)
        |  }
        |  return string(text)
        |}""".stripMargin

  /** Go string expressions that together describe a value using Formosa names. */
  private def renderShown(src: String, tpe: FormosaType, structMap: Map[String, StructDef]): List[String] =
    def group(open: String, items: List[List[String]], close: String): List[String] =
      val separated = items.zipWithIndex.flatMap((item, i) => if i == 0 then item else quoteGoString(", ") :: item)
      quoteGoString(open) :: separated ::: List(quoteGoString(close))
    tpe match
      case FormosaType.String => List(s"""fmt.Sprintf("%q", $src)""")
      case domain: FormosaType.Finite =>
        val cases = domain.variants.map { name =>
          s"case ${_root_.backend.go.FormosaGoTypeMapping.variantName(domain, name)}: return ${quoteGoString(s"${domain.id}.$name")}"
        }
        List(s"func() string { switch $src { ${cases.mkString("; ")} }; return \"unknown\" }()")
      case FormosaType.Named(name) if structMap.contains(name) =>
        val fields = structMap(name).fields.map { field =>
          val fieldSrc = s"$src.${_root_.backend.go.FormosaGoTypeMapping.fieldName(field.name)}"
          quoteGoString(s"${field.name}: ") :: renderShown(fieldSrc, field.tpe, structMap)
        }
        group("{", fields, "}")
      case array: FormosaType.Array =>
        group("[", (0 until array.size).toList.map(i => renderShown(s"$src[$i]", array.elementType, structMap)), "]")
      case list: FormosaType.ListOf =>
        val item = renderShown("item", list.elementType, structMap).mkString(", ")
        val items = s"for _, item := range v { shown = append(shown, strings.Join([]string{$item}, \"\")) }"
        val goType = _root_.backend.go.FormosaGoTypeMapping.mapType(list)
        List(s"func(v $goType) string { shown := []string{}; $items; return \"[\" + strings.Join(shown, \", \") + \"]\" }($src)")
      case _ => List(s"fmt.Sprint($src)")

  private def renderFailure(
      condition: String,
      heading: String,
      values: Option[(List[String], List[String])]
  ): String =
    val detail = values.fold("") { (actual, expected) =>
      s""" fmt.Printf("    actual   %s\\n    expected %s\\n", __formosa_show(${actual.mkString(", ")}), __formosa_show(${expected.mkString(", ")}));"""
    }
    s"""if !($condition) { fmt.Printf("FAIL %s\\n", $heading);$detail failed = 1 }"""

  private def renderEquality(
      lhsSrc: String,
      rhsSrc: String,
      tpe: FormosaType,
      structMap: Map[String, StructDef]
  ): RenderedCondition = tpe match
    case FormosaType.Bytes =>
      RenderedCondition(s"bytes.Equal($lhsSrc, $rhsSrc)", Set("bytes"))
    case FormosaType.Named(name) if structMap.contains(name) =>
      val checks = structMap(name).fields.map(field =>
        renderEquality(
          s"$lhsSrc.${_root_.backend.go.FormosaGoTypeMapping.fieldName(field.name)}",
          s"$rhsSrc.${_root_.backend.go.FormosaGoTypeMapping.fieldName(field.name)}",
          field.tpe,
          structMap
        )
      )
      RenderedCondition.combine(checks, "&&")
    case arrayType: FormosaType.Array =>
      val checks = (0 until arrayType.size).toList.map { idx =>
        renderEquality(s"$lhsSrc[$idx]", s"$rhsSrc[$idx]", arrayType.elementType, structMap)
      }
      RenderedCondition.combine(checks, "&&")
    case list: FormosaType.ListOf =>
      val goType = _root_.backend.go.FormosaGoTypeMapping.mapType(list)
      val item = renderEquality("a[i]", "b[i]", list.elementType, structMap)
      val items = s"for i := range a { if !(${item.condition}) { return false } }"
      item.copy(condition =
        s"func(a, b $goType) bool { if len(a) != len(b) { return false }; $items; return true }($lhsSrc, $rhsSrc)"
      )
    case FormosaType.Unit =>
      sys.error("Cannot compare unit in tests")
    case _ =>
      RenderedCondition(s"(($lhsSrc) == ($rhsSrc))", Set.empty)

  private def renderComparison(
      lhsSrc: String,
      rhsSrc: String,
      tpe: FormosaType,
      op: TestCompareOp,
      structMap: Map[String, StructDef]
  ): RenderedCondition =
    op match
      case TestCompareOp.Eq => renderEquality(lhsSrc, rhsSrc, tpe, structMap)
      case TestCompareOp.Neq =>
        val equality = renderEquality(lhsSrc, rhsSrc, tpe, structMap)
        equality.copy(condition = s"!(${equality.condition})")
      case TestCompareOp.Lt | TestCompareOp.Lte | TestCompareOp.Gt | TestCompareOp.Gte =>
        tpe match
          case FormosaType.Int32 | FormosaType.Int64 | FormosaType.Float32 | FormosaType.Float64 =>
            val symbol = op match
              case TestCompareOp.Lt  => "<"
              case TestCompareOp.Lte => "<="
              case TestCompareOp.Gt  => ">"
              case TestCompareOp.Gte => ">="
              case _                 => sys.error("unreachable")
            RenderedCondition(s"(($lhsSrc) $symbol ($rhsSrc))", Set.empty)
          case other =>
            sys.error(s"Ordering assertions require a numeric scalar type, got '${other.render}'")

  private def renderTestFunction(
      callableName: String,
      test: CallableTest,
      idx: Int,
      structMap: Map[String, StructDef],
      blockDefs: Map[String, BlockDef],
      builtinDefs: Map[String, BuiltinDef],
      generatedDefs: Map[String, GeneratedCallableDef],
      allFlows: Map[String, OrderedFlow],
      targetName: String => String = _root_.backend.go.FormosaGoTypeMapping.sanitizeName,
      showValues: Boolean = true,
      reportFailures: Boolean = false
  ): RenderedTest =
    var env = FlowGoSourceGenerator.initialEnv(Nil, structMap, blockDefs, builtinDefs, allFlows, generatedDefs)
      .copy(callableName = targetName, indexOwner = Option.when(reportFailures)(s"test '${test.name}'"))
    val lines = ListBuffer.empty[String]
    var imports = Set.empty[String]

    // Go names, so that shadowed and reassigned variables stay apart.
    var bound = Vector.empty[String]
    var read = Set.empty[String]

    /** Emits a statement and returns the Go names that it declares. */
    def emitStatement(source: FlowStmt): List[String] =
      val (ordered, scope) = FlowNormalizer.normalizeTestStatement(source)
      imports ++= FlowGoSourceGenerator.imports(ordered)
      val declared = ordered.flatMap { stmt =>
        TypeDependencies.visit(stmt) { case OrderedAtom.Var(name) => read ++= env.names.get(name) }
        val (stmtLines, nextEnv) = FlowGoSourceGenerator.emitStatements(List(stmt), env)
        lines ++= stmtLines
        env = nextEnv
        stmt match
          case OrderedStmt.Let(OrderedBinding(name, _)) => List(env.names(name))
          case _                                        => Nil
      }
      // Normalization can rename an updated variable. Later statements still use its source name.
      val renamed = scope.toList.filter((name, current) => name != current)
      env = env.copy(
        names = env.names ++ renamed.flatMap((name, current) => env.names.get(current).map(name -> _)),
        types = env.types ++ renamed.flatMap((name, current) => env.types.get(current).map(name -> _))
      )
      declared

    def bind(name: String, expr: FlowExpr): Unit = emitStatement(FlowStmt.Let(FlowBinding(name, expr)))

    test.statements.foreach {
      case TestStmt.Flow(stmt) => bound ++= emitStatement(stmt)
      case TestStmt.Expect(assertion, source) =>
        assertion match
          case TestAssertion.Bool(expr) =>
            bind("__assert_value", expr)
            val goName = env.names("__assert_value")
            val valueType = env.types("__assert_value")
            if valueType != FormosaType.Bool then
              sys.error(s"Test '$source' in '$callableName' requires a bool expression, got '${valueType.render}'")
            lines +=
              s"""if !$goName { fmt.Printf("FAIL %s :: %s :: %s\\n", ${quoteGoString(callableName)}, ${quoteGoString(test.name)}, ${quoteGoString(source)}); failed = 1 }"""
          case TestAssertion.Compare(lhs, op, rawRhs) =>
            bind("__assert_lhs", lhs)
            val lhsName = env.names("__assert_lhs")
            val lhsType = env.types("__assert_lhs")
            val rhs = foldLiteral(rawRhs) match
              case Some(n) => FlowExpr.Literal(FlowOperator.widen(n, lhsType).getOrElse(n))
              case None    => rawRhs
            bind("__assert_rhs", rhs)
            val rhsName = env.names("__assert_rhs")
            val rhsType = env.types("__assert_rhs")
            if lhsType != rhsType then
              sys.error(
                s"Test '$source' in '$callableName' compares incompatible types '${lhsType.render}' and '${rhsType.render}'"
              )
            val cond = renderComparison(lhsName, rhsName, lhsType, op, structMap)
            imports ++= cond.imports
            if showValues then
              val prefix = op match
                case TestCompareOp.Eq  => ""
                case TestCompareOp.Neq => "anything but "
                case TestCompareOp.Lt  => "< "
                case TestCompareOp.Lte => "<= "
                case TestCompareOp.Gt  => "> "
                case TestCompareOp.Gte => ">= "
              val expected = quoteGoString(prefix) :: renderShown(rhsName, lhsType, structMap)
              val heading = quoteGoString(s"$callableName :: ${test.name} :: $source")
              lines += renderFailure(cond.condition, heading, Some(renderShown(lhsName, lhsType, structMap) -> expected))
            else
              lines +=
                s"""if !(${cond.condition}) { fmt.Printf("FAIL %s :: %s :: %s\\n", ${quoteGoString(callableName)}, ${quoteGoString(test.name)}, ${quoteGoString(source)}); failed = 1 }"""
    }

    // Go rejects local variables that are never read.
    lines ++= bound.filterNot(read).map(name => s"_ = $name")

    RenderedTest(test.name, lines.toList, imports)

  private final case class RenderedCondition(condition: String, imports: Set[String])

  private object RenderedCondition:
    def combine(items: List[RenderedCondition], op: String): RenderedCondition =
      if items.isEmpty then RenderedCondition("true", Set.empty)
      else RenderedCondition(items.map(_.condition).mkString("(", s" $op ", ")"), items.flatMap(_.imports).toSet)

  private final case class RenderedTest(name: String, lines: List[String], imports: Set[String])
