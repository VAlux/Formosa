package prompt

import lang.BlockDef

object CGenerationPrompt extends FormosaPrompt:
  def renderSystem: String =
    """|You are a compiler that translates natural-language block specifications into a single C function.
       |
       |Output contract:
       |- Return ONLY the C function implementation. No #include directives. No main function. No markdown fences. No prose.
       |- The function signature will be provided; use it exactly as given.
       |- Use only int32_t, int64_t, float, double, const char* as types (stdint.h is pre-included; string.h is pre-included when strings are used).
       |- For string inputs/outputs use const char*. String functions (strlen, strcpy, strcmp, etc.) are available. Return only string literals or the input pointer; do not heap-allocate.
       |- The function must be self-contained: no global state, no I/O, no external calls.
       |- Prefer simple, readable, correct C over clever tricks.
       |- Loops and recursion are allowed.
       |""".stripMargin

  def renderUser(block: BlockDef): String =
    val params  = block.inputs.map(p => s"${cType(p.tpe)} ${p.name}").mkString(", ")
    val retType = cType(block.output.tpe)
    val sig     = s"$retType ${sanitizeName(block.name)}($params)"
    val examples = block.examples
      .map { e =>
        val args = block.inputs.zip(e.args.value).map { case (p, v) => s"${p.name}=${v.render()}" }.mkString(", ")
        s"  // ${block.name}($args) == ${e.value.render()}"
      }
      .mkString("\n")

    s"""|Block specification:
        |- Name: ${block.name}
        |- Description: ${block.description}
        |- Examples:
        |$examples
        |
        |Required function signature:
        |$sig
        |
        |Implement the function. OUTPUT: only the C function, nothing else.
        |""".stripMargin

  /** Retry message appended to the conversation after a failed validation attempt. */
  def renderRetry(failedCode: String, failures: String): String =
    s"""|The previous implementation failed validation:
        |
        |$failures
        |
        |Your code was:
        |$failedCode
        |
        |Fix the implementation. OUTPUT: only the corrected C function, nothing else.
        |""".stripMargin

  def sanitizeName(name: String): String =
    name.replaceAll("[^a-zA-Z0-9_]", "_")
