package lang.compiler

import lang.*
import lang.model.flow.Flow.{CallableTest, FlowBinding, StructDef}
import lang.model.flow.{Flow, FlowStmt, OrderedFlow}
import lang.model.test.{TestAssertion, TestCompareOp, TestStmt}
import lang.model.{BlockDef, BuiltinDef, FormosaType, GeneratedCallableDef, Port}
import lang.source.{SourceTemplateEngine, WebSourceGenerator}
import prompt.CGenerationPrompt

import scala.collection.mutable.ListBuffer

/** Emits C test harnesses for callable-local tests. */
object TestHarnessGenerator:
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
    val jsonTypes = renderedTests.flatMap(_.env.jsonTypes)
    val localTypes = renderedTests.flatMap(_.env.types.values) ++ jsonTypes
    val typedefs = SourceTemplateEngine.renderStructTypedefs(structs, localTypes)
    val jsonSupport = WebSourceGenerator.renderJsonSupport(jsonTypes, structs)
    val externCallees = renderedTests.flatMap(_.callees).distinct.sorted
    val externs =
      SourceTemplateEngine.externDecls(externCallees, blockDefs, allFlows, structMap.keySet, builtinDefs, generatedDefs)
    val testFns = renderedTests.zipWithIndex
      .map { case (rendered, idx) =>
        val fnName = s"__formosa_test_${CGenerationPrompt.sanitizeName(callableName)}_${idx + 1}"
        s"""|static int $fnName(void) {
          |  int failed = 0;
          |  ${rendered.lines.mkString("\n  ")}
          |  return failed;
          |}""".stripMargin
      }
      .mkString("\n\n")
    val runners = renderedTests.indices
      .map(idx => s"failed += __formosa_test_${CGenerationPrompt.sanitizeName(callableName)}_${idx + 1}();")
      .mkString("\n  ")
    s"""|#include <stdbool.h>
        |#include <stdint.h>
        |#include <stdio.h>
        |#include <stdlib.h>
        |#include <string.h>
        |
        |$typedefs
        |$jsonSupport
        |$externs
        |
        |$testFns
        |
        |int main(void) {
        |  int failed = 0;
        |  $runners
        |  if (failed) return 1;
        |  printf("OK");
        |  return 0;
        |}""".stripMargin

  private def syntheticFlow(name: String, statements: List[FlowStmt]): OrderedFlow =
    FlowNormalizer
      .normalize(Flow(name, Nil, Port("_", FormosaType.Unit), statements))
      .fold(
        report => sys.error(report.diagnostics.map(_.message).mkString("\n")),
        identity
      )

  private def renderEquality(
      lhsSrc: String,
      rhsSrc: String,
      tpe: FormosaType,
      structMap: Map[String, StructDef]
  ): String = tpe match
    case FormosaType.String =>
      s"strcmp($lhsSrc, $rhsSrc) == 0"
    case FormosaType.Bytes =>
      s"formosa_bytes_equal($lhsSrc, $rhsSrc)"
    case FormosaType.Named(name) if structMap.contains(name) =>
      val checks = structMap(name).fields.map(field =>
        renderEquality(s"($lhsSrc).${field.name}", s"($rhsSrc).${field.name}", field.tpe, structMap)
      )
      if checks.isEmpty then "1" else checks.mkString("(", " && ", ")")
    case arrayType: FormosaType.Array =>
      val checks = (0 until arrayType.size).toList.map { idx =>
        renderEquality(s"($lhsSrc).data[$idx]", s"($rhsSrc).data[$idx]", arrayType.elementType, structMap)
      }
      if checks.isEmpty then "1" else checks.mkString("(", " && ", ")")
    case FormosaType.Unit =>
      sys.error("Cannot compare unit in tests")
    case _ =>
      s"(($lhsSrc) == ($rhsSrc))"

  private def renderComparison(
      lhsSrc: String,
      rhsSrc: String,
      tpe: FormosaType,
      op: TestCompareOp,
      structMap: Map[String, StructDef]
  ): String =
    op match
      case TestCompareOp.Eq  => renderEquality(lhsSrc, rhsSrc, tpe, structMap)
      case TestCompareOp.Neq => s"!(${renderEquality(lhsSrc, rhsSrc, tpe, structMap)})"
      case TestCompareOp.Lt | TestCompareOp.Lte | TestCompareOp.Gt | TestCompareOp.Gte =>
        tpe match
          case FormosaType.Int32 | FormosaType.Int64 | FormosaType.Float32 | FormosaType.Float64 =>
            val symbol = op match
              case TestCompareOp.Lt  => "<"
              case TestCompareOp.Lte => "<="
              case TestCompareOp.Gt  => ">"
              case TestCompareOp.Gte => ">="
              case _                 => sys.error("unreachable")
            s"(($lhsSrc) $symbol ($rhsSrc))"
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
      allFlows: Map[String, OrderedFlow]
  ): RenderedTest =
    var env = FlowSourceGenerator.initialEnv(Nil, structMap, blockDefs, builtinDefs, allFlows, generatedDefs)
    val lines = ListBuffer.empty[String]
    var callees = Set.empty[String]
    var assertionIdx = 0

    def emitSynthetic(flowName: String, statements: List[FlowStmt]): Unit =
      val ordered = syntheticFlow(flowName, statements)
      callees ++= OrderedFlow.getCalleeNames(ordered)
      val (stmtLines, nextEnv) = FlowSourceGenerator.emitStatements(ordered.statements, env)
      lines ++= stmtLines
      env = nextEnv

    test.statements.foreach {
      case TestStmt.Flow(stmt) =>
        emitSynthetic(s"__test_stmt_${idx}_${lines.size}", List(stmt))
      case TestStmt.Expect(assertion, source) =>
        assertionIdx += 1
        assertion match
          case TestAssertion.Bool(expr) =>
            emitSynthetic(
              s"__assert_bool_${idx}_$assertionIdx",
              List(FlowStmt.Let(FlowBinding("__assert_value", expr)))
            )
            val cName = env.names("__assert_value")
            val valueType = env.types("__assert_value")
            if valueType != FormosaType.Bool then
              sys.error(s"Test '$source' in '$callableName' requires a bool expression, got '${valueType.render}'")
            lines += s"""if (!$cName) { printf("FAIL %s :: %s :: %s\\n", "${callableName}", "${test.name.replace(
                "\"",
                "\\\""
              )}", "${source.replace("\"", "\\\"")}"); failed = 1; }"""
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
            lines += s"""if (!($cond)) { printf("FAIL %s :: %s :: %s\\n", "${callableName}", "${test.name.replace(
                "\"",
                "\\\""
              )}", "${source.replace("\"", "\\\"")}"); failed = 1; }"""
    }

    RenderedTest(test.name, lines.toList, env, callees)

  private final case class RenderedTest(
      name: String,
      lines: List[String],
      env: FlowSourceGenerator.Env,
      callees: Set[String]
  )
