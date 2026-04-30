package lang.source

import shared.Resources

import java.util.regex.Matcher
import scala.collection.mutable

enum CFragment(val resourceName: String):
  case StringBuilder extends CFragment("string_builder.c")
  case HtmlEscape extends CFragment("html_escape.c")
  case JsonBase extends CFragment("json_base.c")
  case FmValueRuntime extends CFragment("fm_value_runtime.c")
  case FmJsonParser extends CFragment("fm_json_parser.c")

object CSourceResources:
  private val Root = "c"
  private val Placeholder = """\$\{([A-Za-z][A-Za-z0-9_]*)\}""".r

  def fragment(fragment: CFragment): String =
    load(s"$Root/fragments/${fragment.resourceName}")

  def renderFragments(required: Iterable[CFragment]): String =
    expandDependencies(required).map(fragment).mkString("\n\n")

  def renderTemplate(name: String, variables: Map[String, String]): String =
    val template = load(s"$Root/templates/$name")
    val placeholders = Placeholder.findAllMatchIn(template).map(_.group(1)).toSet
    val missing = placeholders.diff(variables.keySet)
    val unused = variables.keySet.diff(placeholders)

    if missing.nonEmpty then
      sys.error(s"C template '$name' is missing value(s): ${missing.toList.sorted.mkString(", ")}")
    if unused.nonEmpty then
      sys.error(s"C template '$name' received unused value(s): ${unused.toList.sorted.mkString(", ")}")

    Placeholder.replaceAllIn(template, matched => Matcher.quoteReplacement(variables(matched.group(1))))

  private def load(path: String): String =
    Resources.load(path).map(_.stripSuffix("\n")).getOrElse(sys.error(s"Missing C source resource: $path"))

  private def expandDependencies(required: Iterable[CFragment]): List[CFragment] =
    val emitted = mutable.LinkedHashSet.empty[CFragment]

    def visit(fragment: CFragment): Unit =
      dependencies(fragment).foreach(visit)
      emitted += fragment

    required.foreach(visit)
    emitted.toList

  private def dependencies(fragment: CFragment): List[CFragment] =
    fragment match
      case CFragment.StringBuilder => Nil
      case CFragment.HtmlEscape    => List(CFragment.StringBuilder)
      case CFragment.JsonBase      => List(CFragment.StringBuilder)
      case CFragment.FmValueRuntime =>
        List(CFragment.StringBuilder, CFragment.JsonBase)
      case CFragment.FmJsonParser =>
        List(CFragment.StringBuilder, CFragment.JsonBase, CFragment.FmValueRuntime)
