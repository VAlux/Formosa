package backend.go.source

import shared.Resources

import java.util.regex.Matcher

object ResourceLoader:
  private val Root = "go"
  private val Placeholder = """\$\{([A-Za-z][A-Za-z0-9_]*)\}""".r

  def renderTemplate(name: String, variables: Map[String, String]): String =
    val template = load(s"templates/$name")
    val placeholders = Placeholder.findAllMatchIn(template).map(_.group(1)).toSet
    val missing = placeholders.diff(variables.keySet)
    val unused = variables.keySet.diff(placeholders)

    if missing.nonEmpty then
      sys.error(s"Go template '$name' is missing value(s): ${missing.toList.sorted.mkString(", ")}")
    if unused.nonEmpty then
      sys.error(s"Go template '$name' received unused value(s): ${unused.toList.sorted.mkString(", ")}")

    Placeholder.replaceAllIn(template, matched => Matcher.quoteReplacement(variables(matched.group(1))))

  def load(path: String): String =
    val resourcePath = s"$Root/$path"
    Resources.load(resourcePath).map(_.stripSuffix("\n")).getOrElse(sys.error(s"Missing Go source resource: $resourcePath"))
