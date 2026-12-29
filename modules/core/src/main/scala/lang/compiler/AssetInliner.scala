package lang.compiler

import lang.model.AssetReferences

import java.util.regex.Matcher
import scala.collection.mutable

/** Expand zero-argument ${name()} references recursively, leaving other placeholders literal. */
object AssetInliner:
  def expand(contents: Map[String, String]): Map[String, String] =
    val resolved = mutable.Map.empty[String, String]

    def resolve(name: String, path: List[String]): String =
      if path.contains(name) then
        sys.error(s"StaticAsset reference cycle detected: ${(path :+ name).mkString(" -> ")}")
      resolved.getOrElseUpdate(name, {
        val content = contents.getOrElse(
          name,
          sys.error(s"StaticAsset reference '$${$name()}' targets unknown asset '$name'")
        )
        AssetReferences.pattern.replaceAllIn(content, matched =>
          Matcher.quoteReplacement(resolve(matched.group(1), path :+ name))
        )
      })

    contents.keysIterator.map(name => name -> resolve(name, Nil)).toMap
