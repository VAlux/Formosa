package lang.compiler

import http.{ChatMessage, OpenAIApiClient}
import lang.BlockDef
import prompt.{FormosaPrompt, JsonASTGenerationPrompt, WatGenerationPrompt}

import scala.concurrent.ExecutionContext

final class LLMCompiler(client: OpenAIApiClient) extends Compiler:
  import scala.concurrent.Future

  def generateJsonAST(block: BlockDef)(using executionContext: ExecutionContext): Future[String] =
    Future {
      val sys = ChatMessage("system", JsonASTGenerationPrompt.renderSystem)
      val usr = ChatMessage("user", JsonASTGenerationPrompt.renderUser(block))
      val raw = client.complete(Seq(sys, usr), temperature = 0.2)

      println(s"""raw JSON AST output:
           |${raw}
           |""".stripMargin)

      raw
    }

  def generateWAT(block: BlockDef)(using executionContext: ExecutionContext): Future[String] =
    Future {
      val sys = ChatMessage("system", WatGenerationPrompt.renderSystem)
      val usr = ChatMessage("user", WatGenerationPrompt.renderUser(block))
      val raw = client.complete(Seq(sys, usr), temperature = 0.2)
      val sanitizedWAT = sanitizeWat(raw)

      println(s"""sanitized WAT output:
           |${sanitizedWAT}
           |""".stripMargin)

      sanitizedWAT
    }

  private def sanitizeWat(s: String): String =
    // Remove common ```wat fences or ``` blocks
    val noFences = s
      .replaceAll("WAT:", "")
      .replaceAll("(?s)```wat\\s*", "")
      .replaceAll("(?s)```\\s*", "")
      .replaceAll("(?s)<think>.*?</think>", "")

    // Trim leading/trailing junk and try to clip to the first (module ... ) form
    val start = noFences.indexOf("(module")
    if start >= 0 then
      val clipped = noFences.substring(start)
      // naive: try to find final ')'
      val last = clipped.lastIndexOf(')')
      if last > 0 then clipped.substring(0, last + 1).trim else clipped.trim
    else noFences.trim
