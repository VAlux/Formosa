package prompt

import lang.source.SourceTemplateEngine
import lang.FormosaTypeMapping.mapType
import lang.{BlockDef, FormosaType, StructDef}

object CGenerationPrompt extends FormosaPrompt:
  /** System prompt for pure blocks that return a value. */
  def renderSystem: String =
    """|You are a compiler that translates natural-language block specifications into a single C function.
       |
       |Output contract:
       |- Return ONLY the C function implementation. No #include directives. No main function. No markdown fences. No prose.
       |- The function signature will be provided; use it exactly as given.
       |- Target C23. Use only int32_t, int64_t, float, double, const char*, bool, and any typedef structs/array wrappers given to you.
       |- stdint.h is pre-included. bool, true, and false are C23 keywords — no include needed. string.h is pre-included when strings are used. Struct and array typedefs are pre-defined when needed.
       |- For string inputs/outputs use const char*. String functions (strlen, strcpy, strcmp, etc.) are available. Return only string literals or the input pointer; do not heap-allocate.
       |- The function must be self-contained: no global state, no I/O, no external calls.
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

  /** User prompt containing the block signature, typedef context, description, and examples. */
  def renderUser(block: BlockDef, structs: List[StructDef] = Nil): String =
    val structNames = structs.map(_.name).toSet
    val params = block.inputs.map(p => s"${mapType(p.tpe)} ${p.name}").mkString(", ")
    val retType = mapType(block.output.tpe)
    val sig = s"$retType ${sanitizeName(block.name)}($params)"
    val typedefsSection = SourceTemplateEngine.renderStructTypedefs(structs, block.inputs.map(_.tpe) :+ block.output.tpe)
    val isEffect = block.output.tpe == FormosaType.Unit

    if isEffect then
      s"""|${typedefsSection}Effect block specification:
          |- Name: ${block.name}
          |- Description: ${block.description}
          |- This function must produce its result as a side effect (e.g. print to stdout). It returns void.
          |
          |Required function signature:
          |$sig
          |
          |Implement the function. OUTPUT: only the C function, nothing else.
          |""".stripMargin
    else
      val examples = block.examples
        .map { e =>
          val args = block.inputs.zip(e.args.value).map { case (p, v) => s"${p.name}=${v.render()}" }.mkString(", ")
          s"  // ${block.name}($args) == ${e.value.render()}"
        }
        .mkString("\n")
      s"""|${typedefsSection}Block specification:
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

  /** Retry message appended to the conversation after a failed validation attempt.
    *
    * `extraTypes` must include all block input and output types so that array wrapper typedefs are emitted here,
    * matching the typedef context shown to the model in the original [[renderUser]] call.
    */
  def renderRetry(failedCode: String, failures: String, structs: List[StructDef] = Nil, extraTypes: Iterable[FormosaType] = Nil): String =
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
    name.replaceAll("[^a-zA-Z0-9_]", "_")
