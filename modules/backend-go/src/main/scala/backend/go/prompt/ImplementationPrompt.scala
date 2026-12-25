package prompt

import lang.{BlockDef, PromptInterpolation, StructDef}

object ImplementationPrompt:
  val system: String =
    """Return only scalar implementation IR. No markdown, prose, Go, calls, mutation, or loops.
      |Write zero or more immutable bindings followed by exactly one return, one statement per line.
      |Example for an int input x:
      |let below: bool = x < 0
      |return if below then -x else x
      |Use only inputs and earlier bindings. Do not shadow names or reference result.
      |Types: bool, int (signed wrapping 32-bit), long (signed wrapping 64-bit). Never mix widths.
      |Expressions: decimal integers, true, false, parentheses, unary -, *, +, -, <, <=, >, >=, ==, !=,
      |not, and, or, implies, and (if condition then value else value).
      |Meet every @ensures when all @requires hold. Pass all executable tests.""".stripMargin

  def user(block: BlockDef, structs: List[StructDef]): String =
    val args = block.inputs.map(p => s"${p.name}: ${p.tpe}").mkString(", ")
    val tests = block.tests.map(GoGenerationPrompt.renderTest).mkString("\n")
    s"""block ${block.name}($args) -> ${block.output.tpe}${block.contract.renderInlined}
       |${PromptInterpolation.renderBlockDescription(block, structs)}
       |$tests""".stripMargin
