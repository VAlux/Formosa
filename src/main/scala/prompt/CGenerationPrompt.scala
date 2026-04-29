package prompt

import lang.FormosaTypeMapping.mapType
import lang.source.SourceTemplateEngine
import lang.*
import lang.model.flow.Flow.{CallableTest, FlowBinding, StructDef}
import lang.model.flow.{FlowExpr, FlowLiteral, FlowStmt}
import lang.model.test.{TestAssertion, TestCompareOp, TestStmt}
import lang.model.{BlockDef, FormosaType}

object CGenerationPrompt extends FormosaPrompt:
  private val reservedCSymbols = Set("abs", "div")

  /** System prompt for pure blocks that return a value. */
  def renderSystem: String =
    """|You are a compiler that translates natural-language block specifications into a single C function.
       |
       |Output contract:
       |- Return ONLY the C function implementation. No #include directives. No main function. No markdown fences. No prose.
       |- The function signature will be provided; use it exactly as given.
       |- Target C23. Use only int32_t, int64_t, float, double, const char*, bool, and any typedef structs/array wrappers given to you.
       |- stdint.h is pre-included. bool, true, and false are C23 keywords — no include needed. string.h and stdio.h are pre-included when string handling needs them.
       |- Struct and array typedefs are pre-defined when needed.
       |- Do not emit your own typedefs or repeat typedefs already provided.
       |- For string inputs/outputs use const char*. String functions (strlen, strcpy, strcmp, etc.) are available.
       |- If the output string must be assembled from inputs, return a pointer to a function-local static buffer and use snprintf to fill it. Do not heap-allocate.
       |- The function must be self-contained: no global state other than a function-local static buffer for assembled string outputs, no I/O, no external calls.
       |- Prefer simple, readable, correct C over clever tricks.
       |- Loops and recursion are allowed.
       |""".stripMargin

  /** System prompt for effect blocks whose result is expressed only through side effects. */
  def renderSystemForEffect: String =
    """|You are a compiler that translates natural-language effect block specifications into a single C void function.
       |
       |Output contract:
       |- Return ONLY the C function implementation. No #include directives. No main function. No markdown fences. No prose.
       |- The function signature will be provided; use it exactly as given. The return type is always void.
       |- Target C23. Use only int32_t, int64_t, float, double, const char*, bool, and any typedef structs/array wrappers given to you.
       |- stdint.h, stdio.h, and string.h are pre-included.
       |- I/O is expected and allowed: printf, fprintf, fopen, fwrite, etc. are available.
       |- Prefer simple, readable, correct C over clever tricks.
       |- Loops and recursion are allowed.
       |""".stripMargin

  /** User prompt containing the block signature, typedef context, description, and tests. */
  def renderUser(block: BlockDef, structs: List[StructDef] = Nil): String =
    val structNames = structs.map(_.name).toSet
    val params = block.inputs.map(p => s"${mapType(p.tpe)} ${p.name}").mkString(", ")
    val retType = mapType(block.output.tpe)
    val sig = s"$retType ${sanitizeName(block.name)}($params)"
    val typedefsSection =
      SourceTemplateEngine.renderStructTypedefs(structs, block.inputs.map(_.tpe) :+ block.output.tpe)
    val isEffect = block.output.tpe == FormosaType.Unit
    val renderedDescription = PromptInterpolation.renderBlockDescription(block, structs)

    if isEffect then s"""|${typedefsSection}Effect block specification:
          |- Name: ${block.name}
          |- Description: ${renderedDescription}
          |- This function must produce its result as a side effect (e.g. print to stdout). It returns void.
          |
          |Required function signature:
          |$sig
          |
          |Implement the function. OUTPUT: only the C function, nothing else.
          |""".stripMargin
    else
      val tests = block.tests
        .map(renderTest)
        .mkString("\n")
      s"""|${typedefsSection}Block specification:
          |- Name: ${block.name}
          |- Description: ${renderedDescription}
          |- Tests:
          |$tests
          |
          |Required function signature:
          |$sig
          |
          |Implement the function. OUTPUT: only the C function, nothing else.
          |""".stripMargin

  /** Retry message appended to the conversation after a failed validation attempt.
    *
    * `extraTypes` must include all block input and output types so that array wrapper typedefs are emitted here,
    * matching the typedef context shown to the model in the original [[renderUser]] call.
    */
  def renderRetry(
      failedCode: String,
      failures: String,
      structs: List[StructDef] = Nil,
      extraTypes: Iterable[FormosaType] = Nil
  ): String =
    val typedefsSection = SourceTemplateEngine.renderStructTypedefs(structs, extraTypes)

    s"""|${typedefsSection}
        |The previous implementation failed validation:
        |
        |$failures
        |
        |Your code was:
        |$failedCode
        |
        |Fix the implementation. OUTPUT: only the corrected C function, nothing else.
        |""".stripMargin

  /** Converts a source-level callable name into a C-safe identifier used in prompts and generated code. */
  def sanitizeName(name: String): String =
    val sanitized = name.replaceAll("[^a-zA-Z0-9_]", "_")
    if reservedCSymbols.contains(sanitized) then s"formosa_$sanitized" else sanitized

  private def renderLiteral(value: FlowLiteral): String = value match
    case FlowLiteral.Int32(v)   => v.toString
    case FlowLiteral.Int64(v)   => v.toString
    case FlowLiteral.Float32(v) => s"${v}f"
    case FlowLiteral.Float64(v) => v.toString
    case FlowLiteral.Str(v)     => s""""$v""""
    case FlowLiteral.Bool(v)    => v.toString
    case FlowLiteral.Unit       => "unit"

  private def renderExpr(expr: FlowExpr): String = expr match
    case FlowExpr.Var(name)      => name
    case FlowExpr.Literal(value) => renderLiteral(value)
    case FlowExpr.Call(_, callee, args) =>
      s"$callee(${args.map(renderExpr).mkString(", ")})"
    case FlowExpr.Field(target, name) =>
      s"${renderExpr(target)}.$name"
    case FlowExpr.StructLiteral(fields) =>
      fields.map { case (name, value) => s"$name = ${renderExpr(value)}" }.mkString("{ ", ", ", " }")
    case FlowExpr.ArrayLiteral(items) =>
      items.map(renderExpr).mkString("[", ", ", "]")
    case FlowExpr.Index(target, index) =>
      s"${renderExpr(target)}[${renderExpr(index)}]"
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

  private def renderStmt(stmt: FlowStmt, indent: String): String = stmt match
    case FlowStmt.Let(FlowBinding(name, expr)) => s"$indent$name = ${renderExpr(expr)}"
    case FlowStmt.Discard(expr)                => s"${indent}_ = ${renderExpr(expr)}"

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

  private def renderTest(test: CallableTest): String =
    val lines = test.statements.map {
      case TestStmt.Flow(stmt)           => renderStmt(stmt, "    ")
      case TestStmt.Expect(assertion, _) => s"    expect ${renderAssertion(assertion)}"
    }
    (List(s"  - ${test.name}") ++ lines).mkString("\n")
