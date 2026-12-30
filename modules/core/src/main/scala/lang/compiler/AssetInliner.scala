package lang.compiler

import lang.model.AssetReferences

import java.util.regex.Matcher
import scala.collection.mutable

/** Expands `{{ name() }}` references recursively. The parser has already rejected unknown names and cycles. Text that only
  * looks like a reference stays as it is.
  */
object AssetInliner:
  def expand(contents: Map[String, String]): Map[String, String] =
    val expanded = mutable.Map.empty[String, String]
    def expand(name: String): String =
      expanded.getOrElse(name, {
        val content = AssetReferences.pattern.replaceAllIn(
          contents(name),
          m => Matcher.quoteReplacement(if contents.contains(m.group(1)) then expand(m.group(1)) else m.matched)
        )
        expanded(name) = content
        content
      })
    contents.map((name, _) => name -> expand(name))
