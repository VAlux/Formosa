package prompt

import _root_.backend.go.FormosaGoTypeMapping
import _root_.backend.go.FormosaGoTypeMapping.{literalToGo, mapType}
import lang.model.flow.Flow.{CallableTest, FlowBinding, StructDef}
import lang.model.flow.{FlowExpr, FlowLiteral, FlowStmt}
import lang.model.test.{TestAssertion, TestCompareOp, TestStmt}
import lang.model.{BlockDef, FormosaType}
import _root_.backend.go.source.GoSourceTemplateEngine
import lang.PromptInterpolation

object GoGenerationPrompt extends FormosaPrompt:
  /** Packages offered to models and accepted in supplied code. Changing the list makes stored blocks stale. */
  val Imports: List[String] =
    List("bytes", "encoding/json", "fmt", "html", "math", "os", "strconv", "strings", "time", "unicode/utf8")

  private def result(block: BlockDef): String =
    if block.output.tpe == FormosaType.Unit then "" else s" ${mapType(block.output.tpe)}"

  def signature(block: BlockDef): String =
    val params = block.inputs.map(p => s"${sanitizeName(p.name)} ${mapType(p.tpe)}").mkString(", ")
    s"func ${sanitizeName(block.name)}($params)${result(block)}"

  def functionType(block: BlockDef): String =
    s"func(${block.inputs.map(p => mapType(p.tpe)).mkString(", ")})${result(block)}"

  def sanitizeName(name: String): String = FormosaGoTypeMapping.sanitizeName(name)

  /** System prompt for pure blocks that return a value. */
  override def renderSystem: String =
    s"""|You are a compiler that translates natural-language Formosa block specifications into a single Go function.
       |
       |Output contract:
       |- Return ONLY the Go function implementation. No package declaration. No import block. No main function. No markdown fences. No prose.
       |- The function signature will be provided; use it exactly as given.
       |- Target Go 1.26 and use only the Go standard library.
       |- You may call standard-library functions from packages that are already imported by the validation harness: ${Imports.mkString(", ")}.
       |- Struct and fixed-size array types are pre-defined when needed. Do not emit type declarations.
       |- Formosa string maps to Go string, bytes maps to []byte, int maps to int32, long maps to int64, float maps to float32, and double maps to float64.
       |- The function must be deterministic and self-contained: no global mutable state, no I/O, and no external process/network calls.
       |- Prefer simple, readable, correct Go over clever tricks.
       |- Loops and recursion are allowed.
       |""".stripMargin

  /** System prompt for effect blocks whose result is expressed only through side effects. */
  def renderSystemForEffect: String =
    s"""|You are a compiler that translates natural-language Formosa effect block specifications into a single Go function.
       |
       |Output contract:
       |- Return ONLY the Go function implementation. No package declaration. No import block. No main function. No markdown fences. No prose.
       |- The function signature will be provided; use it exactly as given. The function has no return value.
       |- Target Go 1.26 and use only the Go standard library.
       |- You may call standard-library functions from packages that are already imported by the validation harness: ${Imports.mkString(", ")}.
       |- Struct and fixed-size array types are pre-defined when needed. Do not emit type declarations.
       |- I/O is allowed for effect blocks through the Go standard library.
       |- Prefer simple, readable, correct Go over clever tricks.
       |- Loops and recursion are allowed.
       |""".stripMargin

  /** User prompt containing the block signature, type context, description, and tests. */
  override def renderUser(block: BlockDef, structs: List[StructDef] = Nil): String =
    val sig = signature(block)
    val typesSection = GoSourceTemplateEngine.renderTypeDefinitions(structs, block.inputs.map(_.tpe) :+ block.output.tpe)
    val renderedDescription = PromptInterpolation.renderBlockDescription(block, structs)

    val types =
      if typesSection.isBlank then ""
      else s"""|Available Go types:
               |$typesSection
               |
               |""".stripMargin
    val structMap = structs.map(s => s.name -> s).toMap
    val lists =
      if (block.output :: block.inputs).exists(p => FormosaType.containsList(p.tpe, structMap)) then
        "A Formosa list maps to a Go slice and can be empty.\n\n"
      else ""
    val header = types + lists

    if block.output.tpe == FormosaType.Unit then
      s"""|${header}Effect block specification:
          |- Name: ${block.name}
          |- Description: ${renderedDescription}
          |- This function must produce its result as a side effect. It has no return value.
          |
          |Required function signature:
          |$sig
          |
          |Implement the function. OUTPUT: only the Go function, nothing else.
          |""".stripMargin
    else
      val tests = block.tests.map(renderTest).mkString("\n")
      s"""|${header}Block specification:
          |- Name: ${block.name}
          |- Description: ${renderedDescription}
          |- Tests:
          |$tests
          |
          |Required function signature:
          |$sig
          |
          |Implement the function. OUTPUT: only the Go function, nothing else.
          |""".stripMargin

  /** Retry message appended to the conversation after a failed validation attempt. */
  def renderRetry(
      failedCode: String,
      failures: String,
      structs: List[StructDef] = Nil,
      extraTypes: Iterable[FormosaType] = Nil
  ): String =
    val typesSection = GoSourceTemplateEngine.renderTypeDefinitions(structs, extraTypes)
    val header =
      if typesSection.isBlank then ""
      else s"""|Available Go types:
               |$typesSection
               |
               |""".stripMargin

    s"""|${header}The previous implementation failed validation:
        |
        |$failures
        |
        |Your code was:
        |$failedCode
        |
        |Fix the implementation. OUTPUT: only the corrected Go function, nothing else.
        |""".stripMargin

  private def renderLiteral(value: FlowLiteral): String = value match
    case FlowLiteral.Variant(domain, name) => s"${domain.id}.$name"
    case FlowLiteral.Pattern(name, _, _)      => name
    case FlowLiteral.Unit => "unit"
    case other            => literalToGo(other)

  private def renderExpr(expr: FlowExpr): String = expr match
    case FlowExpr.Var(name)      => name
    case FlowExpr.Literal(value) => renderLiteral(value)
    case FlowExpr.Call(_, callee, args) =>
      s"$callee(${args.map(renderExpr).mkString(", ")})"
    case FlowExpr.Field(target, name) =>
      s"${renderExpr(target)}.$name"
    case FlowExpr.StructLiteral(fields) =>
      fields.map { case (name, value) => s"$name: ${renderExpr(value)}" }.mkString("{ ", ", ", " }")
    case FlowExpr.StructUpdate(base, fields, _, _) =>
      fields.map { case (name, value) => s"$name: ${renderExpr(value)}" }.mkString(s"{ ${renderExpr(base)} with ", ", ", " }")
    case FlowExpr.ArrayLiteral(items, element, _) => FlowExpr.showArray(items, element, renderExpr)
    case FlowExpr.Method(target, name, args, _, _) =>
      s"${renderExpr(target)}.$name(${args.map(renderExpr).mkString(", ")})"
    case FlowExpr.Lambda(params, body) => FlowExpr.showLambda(params, body, renderExpr)
    case FlowExpr.Index(target, index, _) =>
      s"${renderExpr(target)}[${renderExpr(index)}]"
    case FlowExpr.Binary(op, left, right, _) =>
      s"(${renderExpr(left)} ${op.token} ${renderExpr(right)})"
    case FlowExpr.Negate(arg, _) => s"(-${renderExpr(arg)})"
    case FlowExpr.Format(parts, _, _) => FlowExpr.showFormat(parts, renderExpr)
    case FlowExpr.Yield(inner) =>
      s"yield ${renderExpr(inner)}"
    case FlowExpr.Recur(args) =>
      s"recur(${args.map(renderExpr).mkString(", ")})"
    case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
      s"if ${renderExpr(cond)} then ${renderExpr(thenBranch)} else ${renderExpr(elseBranch)}"
    case FlowExpr.Match(scrutinee, cases, defaultBranch, _) =>
      val renderedCases = cases.map(arm => s"case ${renderLiteral(arm.pattern)}: ${renderExpr(arm.body)}")
      val renderedDefault = defaultBranch.map(body => s"default: ${renderExpr(body)}").toList
      (List(s"${renderExpr(scrutinee)} match") ++ renderedCases ++ renderedDefault).mkString("\n")
    case FlowExpr.Do(region) =>
      val statements = region.statements.map(renderStmt(_, "    "))
      (List("do:") ++ statements ++ List(s"    yield ${renderExpr(region.result)}")).mkString("\n")
    case FlowExpr.Loop(bindings, body) =>
      val renderedBindings =
        bindings.map(binding => s"${binding.name} = ${renderExpr(binding.initialValue)}").mkString(", ")
      val renderedBody = body.statements.map(renderStmt(_, "    ")) :+ s"    ${renderExpr(body.result)}"
      (List(s"loop ($renderedBindings):") ++ renderedBody).mkString("\n")

  private def renderStmt(stmt: FlowStmt, indent: String): String = FlowStmt.render(stmt, indent, renderExpr)

  private def renderAssertion(assertion: TestAssertion): String = assertion match
    case TestAssertion.Bool(expr) => renderExpr(expr)
    case TestAssertion.Compare(lhs, op, rhs) =>
      val symbol = op match
        case TestCompareOp.Eq  => "=="
        case TestCompareOp.Neq => "!="
        case TestCompareOp.Lt  => "<"
        case TestCompareOp.Lte => "<="
        case TestCompareOp.Gt  => ">"
        case TestCompareOp.Gte => ">="
      s"${renderExpr(lhs)} $symbol ${renderExpr(rhs)}"

  def renderTest(test: CallableTest): String =
    val lines = test.statements.map {
      case TestStmt.Flow(stmt)           => renderStmt(stmt, "    ")
      case TestStmt.Expect(assertion, _) => s"    expect ${renderAssertion(assertion)}"
    }
    (List(s"  - ${test.name}") ++ lines).mkString("\n")
