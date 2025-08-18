package prompt

import lang.BlockDef

object WatGenerationPrompt:
  /** Map our simple Port types to WAT scalar types (first version). */
  private def watScalar(t: String): String = t match
    case "i32" | "i64" | "f32" | "f64" => t
    case other                         => throw new IllegalArgumentException(s"Unsupported type in v1: $other")

  def renderSystem: String =
    """
      |You are a compiler from natural-language blocks to WebAssembly Text (WAT).
      |TASK: Generate a minimal, valid WAT module that EXPORTS a single function (export "run")
      |with the exact parameter and result types requested. Use only numeric scalars (i32,i64,f32,f64).
      |Do NOT import anything, do NOT reference memory or tables, do NOT print prose.
      |Return ONLY raw WAT with a single (module ...) form. No markdown fences or explanations.
      |Output only valid WebAssembly text format (WAT) targeting the current spec.
      |Use local.get/local.set/local.tee etc... — never the legacy get_local/set_local/tee_local etc...
      |DO NOT ADD ANY CONTENT EXCEPT THE RESULTING WAT CODE, OTHERWISE THAT WILL BREAK COMPILATION!
      |""".stripMargin

  def renderUser(block: BlockDef): String =
    val params = block.inputs.map(p => watScalar(p.tpe))
    val result = watScalar(block.output.tpe)

    val paramSig = params.map(t => s"(param $t)").mkString(" ")
    val resultSig = s"(result $result)"
    val spec =
      s"""Specification:
         |- Name: ${block.name}
         |- Inputs: ${block.inputs.map(p => s"${p.name}:${p.tpe}").mkString(", ")}
         |- Output: ${block.output.name}:${block.output.tpe}
         |- Description: ${block.description}
         |""".stripMargin

    // Suggest a stub body pattern to bias toward valid code.
    s"""
       |Target signature for (export "run"): $paramSig $resultSig
       |$spec
       |CONSTRAINTS:
       |- The module must be self-contained.
       |- Use the exact WAT specification!
       |- Use the following signature: (func (export "run") $paramSig $resultSig ...).
       |- If there is no result, omit (result ...) and provide a no-op body (e.g., (nop)).
       |- Implement a straightforward algorithm that matches the Description.
       |- Do not overoptimize the solution right away, just get everything running correctly.
       |OUTPUT: Only the WAT. No extra text.
       |""".stripMargin
