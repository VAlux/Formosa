package lang.model

import lang.{Diagnostic, DiagnosticDomain, ProgramDef}
import lang.model.GeneratedCallableDef.Asset

import scala.util.matching.Regex

/** References such as `{{ styles() }}`, which put a static asset into another asset or a template. */
object AssetReferences:
  private val call = raw"\s*([A-Za-z_][A-Za-z0-9_]*)\s*\(\s*\)\s*"

  val pattern: Regex = s"\\{\\{$call\\}\\}".r

  /** Content of a placeholder that is a reference. */
  val inner: Regex = call.r

  /** Syntax before templates. It's plain text now, because scripts use it too. */
  private val old = s"\\$$\\{$call\\}".r

  private def find(syntax: Regex, content: String): List[(String, Int)] =
    syntax.findAllMatchIn(content).map(m => m.group(1) -> m.start).toList

  /** Referenced names with their offsets. */
  def positions(content: String): List[(String, Int)] = find(pattern, content)

  /** Distinct referenced names in order. */
  def extract(content: String): List[String] = positions(content).map(_._1).distinct

  /** Names of static assets that a generated callable includes. */
  def extract(generated: GeneratedCallableDef): List[String] = generated match
    case asset: Asset if asset.templated => extract(asset.content)
    case _                               => Nil

  /** Warnings for references to known assets in the old syntax. */
  def outdated(program: ProgramDef): List[Diagnostic] =
    val known = program.staticAssets.map(_.name).toSet
    val contents = program.staticAssets.map(a => a.name -> a.body.content) ++
      program.generatedCallables.collect { case a: Asset if a.templated => a.name -> a.content }
    for
      (owner, content) <- contents
      (name, offset) <- find(old, content) if known(name)
    yield Diagnostic(
      DiagnosticDomain.parsing,
      s"'$${$name()}' in '$owner' is plain text now. Write {{ $name() }} to include the asset '$name'",
      program.sources.inContent(owner, content, offset)
    )
