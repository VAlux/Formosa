package lang.parser

import lang.SourceRef

/** Character position inside an inline expression. The constant text keeps positions out of fingerprints. */
private[lang] final class SourceOffset(val value: Int):
  override def toString: String = "offset"

/** Source line of every physical line in an inline expression, by the offset where that line starts. */
private[lang] final class SourceLines(starts: List[(Int, SourceRef)]):
  def at(offset: SourceOffset): Option[SourceRef] =
    starts.takeWhile(_._1 <= offset.value).lastOption.orElse(starts.headOption).map(_._2)
  def isEmpty: Boolean = starts.isEmpty
  override def toString: String = "lines"

private[lang] object SourceLines:
  val none: SourceLines = SourceLines(Nil)
