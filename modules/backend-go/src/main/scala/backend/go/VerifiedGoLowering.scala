package backend.go

import backend.go.FormosaGoTypeMapping.{mapType, sanitizeName}
import backend.go.source.GoSourceTemplateEngine
import lang.backend.GeneratedArtifact
import lang.verification.{BlockImplementation, Operator, Predicate}
import lang.verification.Predicate.*

/** The IR is total and pure. Evaluate each subexpression exactly once, including both arms of a choice. Materialize
  * literals in variables so Go constant folding cannot reject wrapping arithmetic.
  */
object VerifiedGoLowering:
  def lower(ir: BlockImplementation): GeneratedArtifact =
    val block = ir.block
    val name = sanitizeName(block.name)
    val args = block.inputs.zipWithIndex.map((p, i) => s"a$i ${mapType(p.tpe)}").mkString(", ")
    var env = block.inputs.zipWithIndex.map((p, i) => p.name -> s"a$i").toMap
    val body = new StringBuilder
    var next = 0

    def emit(term: Predicate): String =
      def bind(expr: String): String =
        val id = s"v$next"
        next += 1
        body.append(s"\t$id := $expr\n")
        id
      term match
        case Ref(key, _)    => env(key)
        case Number(n, tpe) => bind(s"${mapType(tpe)}($n)")
        case Truth(b)       => bind(b.toString)
        case Neg(arg)       => bind(s"-${emit(arg)}")
        case Not(arg)       => bind(s"!${emit(arg)}")
        case Binary(op, l, r) =>
          val left = emit(l)
          val right = emit(r)
          val expr = op match
            case Operator.And     => s"$left && $right"
            case Operator.Or      => s"$left || $right"
            case Operator.Implies => s"!$left || $right"
            case _                => s"$left ${op.token} $right"
          bind(expr)
        case Choose(cond, yes, no) =>
          val test = emit(cond)
          val positive = emit(yes)
          val result = bind(emit(no))
          body.append(s"\tif $test {\n\t\t$result = $positive\n\t}\n")
          result

    ir.bindings.foreach { (key, value) =>
      val id = emit(value)
      env = env.updated(key, id)
      body.append(s"\t_ = $id\n")
    }
    val result = emit(ir.result)
    val function = s"func $name($args) ${mapType(block.output.tpe)} {\n$body\treturn $result\n}"
    GeneratedArtifact.single(
      GeneratedArtifact.GoBackendId,
      s"$name.go",
      GoSourceTemplateEngine.renderGoFile(Nil, function)
    )
