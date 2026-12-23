package lang.verification

import lang.{BlockDef, DiagnosticDomain, Result, SourceRef}
import lang.model.{BlockKind, FormosaType}
import lang.model.FormosaType.{Bool, Int32, Int64}

/** Closed, total scalar expressions. Only the checker can construct an implementation. */
final class BlockImplementation private (
    val block: BlockDef,
    val bindings: List[(String, Predicate)],
    val result: Predicate
):
  def canonical: String =
    val lines = bindings.map((name, value) => s"let $name: ${value.tpe} = ${value.canonical}")
    (lines :+ s"return ${result.canonical}").mkString("\n")

object BlockImplementation:
  private val binding = """let\s+([a-zA-Z_][a-zA-Z_0-9]*)\s*:\s*(int|long|bool)\s*=\s*(.+)""".r
  private val returning = """return\s+(.+)""".r
  private val reserved = Set("if", "then", "else", "not", "true", "false", "result", "let", "return") ++
    Operator.values.map(_.token)

  def validateSignature(block: BlockDef): Result[Unit] =
    def invalid(reason: String) =
      Result.failure(DiagnosticDomain.verification, s"Cannot verify block '${block.name}' ($reason)")
    val names = block.inputs.map(_.name)
    if block.kind != BlockKind.Function || block.isEffect || block.effectiveEffects.nonEmpty then
      invalid("expected a pure function")
    else if block.contract.ensures.isEmpty then invalid("missing @ensures")
    else if !(block.output :: block.inputs).forall(p => Set[FormosaType](Int32, Int64, Bool)(p.tpe)) then
      invalid("expected int, long or bool")
    else if names.distinct.size != names.size || names.exists(reserved) then invalid("ambiguous input names")
    else Right(())

  def parse(block: BlockDef, text: String): Result[BlockImplementation] =
    validateSignature(block).flatMap { _ =>
      val lines = text.linesIterator.map(_.trim).filter(_.nonEmpty).toList
      val locals = List.newBuilder[(String, Predicate)]
      var env = block.inputs.map(p => p.name -> p.tpe).toMap
      def source(line: Int) = SourceRef(s"<IR for ${block.name}>", line)
      def fail(message: String, line: Int): Nothing = throw ContractTypeChecker.Error(message, source(line))
      def read(expr: String, tpe: FormosaType, line: Int): Predicate =
        ContractTypeChecker.expression(expr, source(line), env, tpe, allowConditional = true)
      try
        if lines.isEmpty then fail("Expected return expression", 1)
        lines.init.zipWithIndex.foreach {
          case (binding(name, sort, expr), index) =>
            if env.contains(name) || reserved(name) then fail(s"Duplicate or reserved name '$name'", index + 1)
            val tpe = Map("int" -> Int32, "long" -> Int64, "bool" -> Bool)(sort)
            locals += name -> read(expr, tpe, index + 1)
            env = env.updated(name, tpe)
          case (_, index) => fail("Expected let name: type = expression", index + 1)
        }
        lines.last match
          case returning(expr) =>
            val result = read(expr, block.output.tpe, lines.size)
            Right(new BlockImplementation(block, locals.result(), result))
          case _ => fail("Expected final return expression", lines.size)
      catch
        case error: ContractTypeChecker.Error =>
          Result.failure(DiagnosticDomain.verification, s"Invalid IR: ${error.message}", Some(error.source))
    }
