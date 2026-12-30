package lang.model

import lang.model.GeneratedCallableDef.Asset

import scala.util.matching.Regex

/** References such as `{{ styles() }}`, which put a static asset into another asset or a template. The name can have a
  * module prefix, as in `{{ pages.styles() }}`.
  */
object AssetReferences:
  private val call = raw"\s*([A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)?)\s*\(\s*\)\s*"

  val pattern: Regex = s"\\{\\{$call\\}\\}".r

  /** Content of a placeholder that is a reference. */
  val inner: Regex = call.r

  /** Referenced names with their offsets. */
  def positions(content: String): List[(String, Int)] =
    pattern.findAllMatchIn(content).map(m => m.group(1) -> m.start).toList

  /** Replaces the name in each reference. */
  def rename(content: String, full: String => String): String =
    pattern.replaceAllIn(
      content,
      found =>
        val name = found.group(1)
        Regex.quoteReplacement(if full(name) == name then found.matched else s"{{ ${full(name)}() }}")
    )

  /** Distinct referenced names in order. */
  def extract(content: String): List[String] = positions(content).map(_._1).distinct

  /** Names of static assets that a generated callable includes. */
  def extract(generated: GeneratedCallableDef): List[String] = generated match
    case asset: Asset if asset.templated => extract(asset.content)
    case _                               => Nil
