package lang.compiler

import http.{CompletionResult, TokenUsage}
import lang.model.BlockDef

import scala.collection.mutable

enum CrystallizationBlockOrigin derives CanEqual:
  case Generated
  case CacheHit
  case Bundled

  def render: String = this match
    case Generated => "generated"
    case CacheHit  => "cache-hit"
    case Bundled   => "bundled"

final case class CrystallizationLlmStats(
    provider: String,
    model: String,
    temperature: Double,
    attempts: Int,
    usage: TokenUsage
)

final case class CrystallizationBlockReport(
    blockName: String,
    origin: CrystallizationBlockOrigin,
    attempts: Int,
    usage: TokenUsage,
    llm: Option[CrystallizationLlmStats]
)

final case class CrystallizationRunReport(blocks: List[CrystallizationBlockReport]):
  lazy val totals: TokenUsage =
    blocks.foldLeft(TokenUsage.Zero)((acc, block) => acc + block.usage)

  def generatedCount: Int = blocks.count(_.origin == CrystallizationBlockOrigin.Generated)

  def cachedCount: Int = blocks.count(_.origin == CrystallizationBlockOrigin.CacheHit)

  def bundledCount: Int = blocks.count(_.origin == CrystallizationBlockOrigin.Bundled)

object CrystallizationRunReport:
  val Empty: CrystallizationRunReport = CrystallizationRunReport(Nil)

trait CrystallizationMiddleware:
  def onRunStarted(blocks: Seq[BlockDef]): Unit = ()

  def onBlockStarted(block: BlockDef): Unit = ()

  def onLlmCallCompleted(block: BlockDef, attempt: Int, result: CompletionResult, temperature: Double): Unit = ()

  def onBlockFinished(block: BlockDef, origin: CrystallizationBlockOrigin): Unit = ()

  def onBlockFailed(block: BlockDef, error: Throwable): Unit = ()

  def onRunFinished(): Unit = ()

  def blockReport(blockName: String): Option[CrystallizationBlockReport] = None

  def runReport: Option[CrystallizationRunReport] = None

final class CrystallizationMiddlewareChain(private val middlewares: List[CrystallizationMiddleware]):
  def onRunStarted(blocks: Seq[BlockDef]): Unit =
    middlewares.foreach(_.onRunStarted(blocks))

  def onBlockStarted(block: BlockDef): Unit =
    middlewares.foreach(_.onBlockStarted(block))

  def onLlmCallCompleted(block: BlockDef, attempt: Int, result: CompletionResult, temperature: Double): Unit =
    middlewares.foreach(_.onLlmCallCompleted(block, attempt, result, temperature))

  def onBlockFinished(block: BlockDef, origin: CrystallizationBlockOrigin): Unit =
    middlewares.foreach(_.onBlockFinished(block, origin))

  def onBlockFailed(block: BlockDef, error: Throwable): Unit =
    middlewares.foreach(_.onBlockFailed(block, error))

  def onRunFinished(): Unit =
    middlewares.foreach(_.onRunFinished())

  def blockReport(blockName: String): Option[CrystallizationBlockReport] =
    middlewares.view.flatMap(_.blockReport(blockName)).headOption

  def runReport: Option[CrystallizationRunReport] =
    middlewares.view.flatMap(_.runReport).headOption

object CrystallizationMiddlewareChain:
  def apply(middlewares: List[CrystallizationMiddleware]): CrystallizationMiddlewareChain =
    new CrystallizationMiddlewareChain(middlewares)

  val empty: CrystallizationMiddlewareChain = CrystallizationMiddlewareChain(Nil)

final class TokenUsageMiddleware extends CrystallizationMiddleware:
  private case class MutableBlockStats(
      blockName: String,
      var origin: Option[CrystallizationBlockOrigin] = None,
      var attempts: Int = 0,
      var usage: TokenUsage = TokenUsage.Zero,
      var llm: Option[CrystallizationLlmStats] = None
  ):
    def toFinishedReport: Option[CrystallizationBlockReport] =
      origin.map { currentOrigin =>
        CrystallizationBlockReport(
          blockName = blockName,
          origin = currentOrigin,
          attempts = attempts,
          usage = usage,
          llm = llm
        )
      }

    def toGeneratedReport: Option[CrystallizationBlockReport] =
      Option.when(llm.nonEmpty || attempts > 0 || usage != TokenUsage.Zero) {
        CrystallizationBlockReport(
          blockName = blockName,
          origin = origin.getOrElse(CrystallizationBlockOrigin.Generated),
          attempts = attempts,
          usage = usage,
          llm = llm
        )
      }

  private val blocks = mutable.LinkedHashMap.empty[String, MutableBlockStats]

  override def onRunStarted(runBlocks: Seq[BlockDef]): Unit =
    blocks.clear()
    runBlocks.foreach(block => blocks.update(block.name, MutableBlockStats(blockName = block.name)))

  override def onBlockStarted(block: BlockDef): Unit =
    blocks.getOrElseUpdate(block.name, MutableBlockStats(blockName = block.name))

  override def onLlmCallCompleted(block: BlockDef, attempt: Int, result: CompletionResult, temperature: Double): Unit =
    val current = blocks.getOrElseUpdate(block.name, MutableBlockStats(blockName = block.name))
    current.attempts = attempt
    current.usage = current.usage + result.usage
    current.llm = Some(
      current.llm match
        case Some(existing) =>
          existing.copy(
            provider = result.provider,
            model = result.model,
            temperature = temperature,
            attempts = current.attempts,
            usage = current.usage
          )
        case None =>
          CrystallizationLlmStats(
            provider = result.provider,
            model = result.model,
            temperature = temperature,
            attempts = current.attempts,
            usage = current.usage
          )
    )

  override def onBlockFinished(block: BlockDef, origin: CrystallizationBlockOrigin): Unit =
    val current = blocks.getOrElseUpdate(block.name, MutableBlockStats(blockName = block.name))
    current.origin = Some(origin)

  override def blockReport(blockName: String): Option[CrystallizationBlockReport] =
    blocks.get(blockName).flatMap(_.toGeneratedReport)

  override def runReport: Option[CrystallizationRunReport] =
    Some(CrystallizationRunReport(blocks.values.toList.flatMap(_.toFinishedReport)))
