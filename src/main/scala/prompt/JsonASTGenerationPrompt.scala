package prompt

import lang.BlockDef

object JsonASTGenerationPrompt extends FormosaPrompt:
  def renderSystem: String =
    """
      |You are the Human language to the json AST compiler.
      |
      |Your task: convert a single block specification (English) into a JSON abstract syntax tree for a WebAssembly function.
      |
      |Output contract:
      |- Return a SINGLE JSON object that conforms EXACTLY to the schema below.
      |- No markdown, no code fences, no comments, no extra keys, no trailing text.
      |
      |Semantics:
      |- Produce one function only, named "run".
      |- Params are ordered by the block’s Inputs (index 0..N-1).
      |- Results: 0 or 1 scalar.
      |- No imports, no memory/table, no control flow, no calls.
      |
      |Validation rules you must respect:
      |- The final stack depth must equal the number of results (0 or 1).
      |- For integers, choose div_s (signed) or div_u (unsigned) as appropriate.
      |- Types must match end-to-end (i32/i64/f32/f64).
      |""".stripMargin

  def renderUser(block: BlockDef): String =
    val params = block.inputs.map(p => watScalar(p.tpe))
    val result = watScalar(block.output.tpe)

    val spec =
      s"""Specification:
         |- Name: ${block.name}
         |- Inputs: ${block.inputs.map(p => s"${p.name}:${p.tpe}").mkString(", ")}
         |- Output: ${block.output.name}:${block.output.tpe}
         |- Description: ${block.description}
         |- Examples: ${block.examples
          .map(e => s"[${e.args.value.mkString(", ")}] => ${e.value.render()}")
          .mkString("\n")}
         |""".stripMargin

    s"""
       |$spec
       |
       |CONSTRAINTS:
       |- Implement a pure function that satisfies the examples.
       |- Use only the instruction set allowed in the schema.
       |- Map inputs to param indices in order (IN[0] is first input, etc.).
       |- If integer division is used, pick div_s or div_u explicitly.
       |- Prefer the simplest correct program (fewest ops).
       |OUTPUT: ONLY the JSON object for schema. No prose, no extra text.
       |""".stripMargin
