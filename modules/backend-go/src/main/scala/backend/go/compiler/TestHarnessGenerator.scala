package lang.compiler

import lang.*
import _root_.backend.go.FormosaGoTypeMapping.quoteGoString
import lang.model.flow.Flow.{CallableTest, FlowBinding, StructDef}
import lang.model.flow.{Flow, FlowStmt, OrderedFlow}
import lang.model.test.{TestAssertion, TestCompareOp, TestStmt}
import lang.model.{BlockDef, BuiltinDef, FormosaType, GeneratedCallableDef, Port}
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
      renderTestFunction(owner, test, index, Map.empty, blocks, Map.empty, Map.empty, flows, callableName)
    }
    val body = rendered.zipWithIndex.map { (test, index) =>
      s"""func TestFormosa$index(t *testing.T) {
         |  failed := 0
         |  ${test.lines.mkString("\n  ")}
         |  if failed != 0 { t.Fail() }
         |}""".stripMargin
    }.mkString("\n\n")
    GoSourceTemplateEngine.renderGoFile(Set("testing", "fmt") ++ rendered.flatMap(_.imports), body, packageName)

  def renderCallableTests(
      callableName: String,
      tests: List[CallableTest],
      blockDefs: Map[String, BlockDef],
      builtinDefs: Map[String, BuiltinDef],
      generatedDefs: Map[String, GeneratedCallableDef],
      allFlows: Map[String, OrderedFlow],
      structs: List[StructDef]
  ): String =
    val structMap = structs.map(s => s.name -> s).toMap
    val renderedTests = tests.zipWithIndex.map { case (test, idx) =>
      renderTestFunction(callableName, test, idx + 1, structMap, blockDefs, builtinDefs, generatedDefs, allFlows)
    }
    val imports = Set("fmt", "os") ++ renderedTests.flatMap(_.imports)
    val testFns = renderedTests.zipWithIndex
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
    GoSourceTemplateEngine.renderGoFile(
      imports,
      s"""|$testFns
          |
          |func main() {
          |  failed := 0
          |  $runners
          |  if failed != 0 {
          |    os.Exit(1)
          |  }
          |  fmt.Print("OK")
          |}""".stripMargin
    )

  private def syntheticFlow(name: String, statements: List[FlowStmt]): OrderedFlow =
    FlowNormalizer
      .normalize(Flow(name, Nil, Port("_", FormosaType.Unit), statements))
      .fold(report => sys.error(report.diagnostics.map(_.message).mkString("\n")), identity)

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
      targetName: String => String = _root_.backend.go.FormosaGoTypeMapping.sanitizeName
  ): RenderedTest =
    var env = FlowGoSourceGenerator.initialEnv(Nil, structMap, blockDefs, builtinDefs, allFlows, generatedDefs)
      .copy(callableName = targetName)
    val lines = ListBuffer.empty[String]
    var imports = Set.empty[String]
    var assertionIdx = 0

    def emitSynthetic(flowName: String, statements: List[FlowStmt]): Unit =
      val ordered = syntheticFlow(flowName, statements)
      val (stmtLines, nextEnv) = FlowGoSourceGenerator.emitStatements(ordered.statements, env)
      lines ++= stmtLines
      env = nextEnv

    test.statements.foreach {
      case TestStmt.Flow(stmt) =>
        emitSynthetic(s"__test_stmt_${idx}_${lines.size}", List(stmt))
      case TestStmt.Expect(assertion, source) =>
        assertionIdx += 1
        assertion match
          case TestAssertion.Bool(expr) =>
            emitSynthetic(s"__assert_bool_${idx}_$assertionIdx", List(FlowStmt.Let(FlowBinding("__assert_value", expr))))
            val goName = env.names("__assert_value")
            val valueType = env.types("__assert_value")
            if valueType != FormosaType.Bool then
              sys.error(s"Test '$source' in '$callableName' requires a bool expression, got '${valueType.render}'")
            lines +=
              s"""if !$goName { fmt.Printf("FAIL %s :: %s :: %s\\n", ${quoteGoString(callableName)}, ${quoteGoString(test.name)}, ${quoteGoString(source)}); failed = 1 }"""
          case TestAssertion.Compare(lhs, op, rhs) =>
            emitSynthetic(s"__assert_lhs_${idx}_$assertionIdx", List(FlowStmt.Let(FlowBinding("__assert_lhs", lhs))))
            val lhsName = env.names("__assert_lhs")
            val lhsType = env.types("__assert_lhs")
            emitSynthetic(s"__assert_rhs_${idx}_$assertionIdx", List(FlowStmt.Let(FlowBinding("__assert_rhs", rhs))))
            val rhsName = env.names("__assert_rhs")
            val rhsType = env.types("__assert_rhs")
            if lhsType != rhsType then
              sys.error(
                s"Test '$source' in '$callableName' compares incompatible types '${lhsType.render}' and '${rhsType.render}'"
              )
            val cond = renderComparison(lhsName, rhsName, lhsType, op, structMap)
            imports ++= cond.imports
            lines +=
              s"""if !(${cond.condition}) { fmt.Printf("FAIL %s :: %s :: %s\\n", ${quoteGoString(callableName)}, ${quoteGoString(test.name)}, ${quoteGoString(source)}); failed = 1 }"""
    }

    RenderedTest(test.name, lines.toList, imports)

  private final case class RenderedCondition(condition: String, imports: Set[String])

  private object RenderedCondition:
    def combine(items: List[RenderedCondition], op: String): RenderedCondition =
      if items.isEmpty then RenderedCondition("true", Set.empty)
      else RenderedCondition(items.map(_.condition).mkString("(", s" $op ", ")"), items.flatMap(_.imports).toSet)

  private final case class RenderedTest(name: String, lines: List[String], imports: Set[String])
