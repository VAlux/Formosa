package lang.model

/** Shared `${name()}` reference extractor for asset content.
  *
  * The same grammar is enforced by [[lang.compiler.AssetInliner]] when expanding references at link time and by
  * `ProgramTrace` when computing reachability — sharing it keeps both call sites in lockstep.
  */
object AssetReferences:
  /** Matches `${\s*<ident>\s*(\s*)\s*}`. Tokens without parens are not references. */
  val pattern: scala.util.matching.Regex = raw"\$$\{\s*([A-Za-z_][A-Za-z0-9_]*)\s*\(\s*\)\s*\}".r

  /** Returns the distinct list of referenced names appearing as `${name()}` markers in `content`, preserving the order
    * of first occurrence.
    */
  def extract(content: String): List[String] =
    val seen = scala.collection.mutable.LinkedHashSet.empty[String]
    pattern.findAllMatchIn(content).foreach(m => seen += m.group(1))
    seen.toList
