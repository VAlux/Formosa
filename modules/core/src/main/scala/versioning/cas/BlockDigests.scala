package versioning.cas

import lang.*
import lang.backend.LanguageBackend
import lang.model.flow.Flow.{FlowBinding, StructDef}
import lang.model.flow.{FlowExpr, FlowLiteral, FlowStmt}
import lang.model.test.{TestAssertion, TestCompareOp, TestStmt}
import lang.model.{BlockDef, BlockKind, FormosaType}
import ujson.{Arr, Obj}

import java.security.MessageDigest

object BlockDigests:
  /** Stable JSON payload representing the public block contract plus dependent struct shapes. */
  def signaturePayload(blockDef: BlockDef, structs: List[StructDef] = Nil, backend: LanguageBackend): String =
    val structsJson = Arr
      .from(structs.map { s =>
        Obj(
          "name" -> s.name,
          "fields" -> Arr.from(s.fields.map(f => Obj("n" -> f.name, "t" -> f.tpe.render)))
        )
      })
      .render()
    Obj(
      "backend" -> backend.id.value,
      "block" -> normalizeBlock(blockDef),
      "backendSignature" -> backend.blockSignaturePayload(blockDef, structs),
      "structs" -> structsJson
    ).render()

  /** Computes the digest used for cache invalidation from the parsed block definition and dependent structs. */
  def defDigest(blockDef: BlockDef, structs: List[StructDef] = Nil, backend: LanguageBackend): String =
    sha256Hex(signaturePayload(blockDef, structs, backend).getBytes("UTF-8"))

  /** Normalizes the parsed block definition into the stable JSON payload used for digesting. */
  def normalizeBlock(block: BlockDef): String =
    Obj(
      "name" -> block.name,
      "inputs" -> Arr.from(block.inputs.map(p => Obj("n" -> p.name, "t" -> p.tpe.render))),
      "output" -> Obj("n" -> block.output.name, "t" -> block.output.tpe.render),
      "promptTemplate" -> block.effectivePromptTemplate.canonical,
      "kind" -> (block.kind match {
        case BlockKind.Function => "function"
        case BlockKind.Asset(contentType, outputPath) =>
          s"asset:${contentType.mime}:$outputPath"
        case BlockKind.StaticAsset(contentType, outputPath, content) =>
          s"static-asset:${contentType.mime}:$outputPath:${sha256Hex(content.getBytes("UTF-8"))}"
      }),
      "tests" -> Arr.from(
        block.tests.map(test =>
          Obj(
            "name" -> test.name,
            "stmts" -> Arr.from(test.statements.map {
              case TestStmt.Flow(stmt) => Obj("kind" -> "flow", "value" -> renderStmt(stmt))
              case TestStmt.Expect(assertion, source) =>
                Obj("kind" -> "expect", "value" -> renderAssertion(assertion), "src" -> source)
            })
          )
        )
      )
    ).render()

  private def renderLiteral(value: FlowLiteral): String = value match
    case FlowLiteral.Int32(v)   => v.toString
    case FlowLiteral.Int64(v)   => v.toString
    case FlowLiteral.Float32(v) => s"${v}f"
    case FlowLiteral.Float64(v) => v.toString
    case FlowLiteral.Str(v)     => s""""$v""""
    case FlowLiteral.Bool(v)    => v.toString
    case FlowLiteral.Variant(domain, name) => s"${domain.id}.$name"
    case FlowLiteral.Pattern(name, _, _)      => name
    case FlowLiteral.Unit       => "unit"

  private def renderExpr(expr: FlowExpr): String = expr match
    case FlowExpr.Var(name)      => name
    case FlowExpr.Literal(value) => renderLiteral(value)
    case FlowExpr.Call(_, callee, args) =>
      s"$callee(${args.map(renderExpr).mkString(",")})"
    case FlowExpr.Field(target, name) =>
      s"${renderExpr(target)}.$name"
    case FlowExpr.StructLiteral(fields) =>
      fields.map { case (name, value) => s"$name=${renderExpr(value)}" }.mkString("{", ",", "}")
    case FlowExpr.ArrayLiteral(items) =>
      items.map(renderExpr).mkString("[", ",", "]")
    case FlowExpr.Index(target, index) =>
      s"${renderExpr(target)}[${renderExpr(index)}]"
    case FlowExpr.Yield(inner) =>
      s"yield ${renderExpr(inner)}"
    case FlowExpr.Recur(args) =>
      s"recur(${args.map(renderExpr).mkString(",")})"
    case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
      s"if ${renderExpr(cond)} then ${renderExpr(thenBranch)} else ${renderExpr(elseBranch)}"
    case FlowExpr.Match(scrutinee, cases, defaultBranch, _) =>
      val renderedCases = cases.map(arm => s"case ${renderLiteral(arm.pattern)}:${renderExpr(arm.body)}")
      val renderedDefault = defaultBranch.map(body => s"default:${renderExpr(body)}").toList
      (List(s"${renderExpr(scrutinee)} match") ++ renderedCases ++ renderedDefault).mkString("|")
    case FlowExpr.Do(region) =>
      (region.statements.map(renderStmt) :+ s"yield ${renderExpr(region.result)}").mkString("do{", ";", "}")
    case FlowExpr.Loop(bindings, body) =>
      val renderedBindings =
        bindings.map(binding => s"${binding.name}=${renderExpr(binding.initialValue)}").mkString(",")
      val renderedBody = (body.statements.map(renderStmt) :+ renderExpr(body.result)).mkString(";")
      s"loop($renderedBindings){$renderedBody}"

  private def renderStmt(stmt: FlowStmt): String = stmt match
    case FlowStmt.Let(FlowBinding(name, expr)) => s"$name=${renderExpr(expr)}"
    case FlowStmt.Discard(expr)                => s"_=${renderExpr(expr)}"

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
      s"${renderExpr(lhs)}$symbol${renderExpr(rhs)}"

  private def sha256Hex(bytes: Array[Byte]): String =
    val md = MessageDigest.getInstance("SHA-256")
    md.update(bytes)
    md.digest.map(b => f"$b%02x").mkString
