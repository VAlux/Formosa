package lang.model

/** Set of effect capability names used by flows, blocks, and builtins.
 *
 * Capability names are intentionally plain strings for now so the language can grow provider families such as
 * `terminal`, `time`, `random`, or finer-grained names like `console.read` without changing the model shape.
 */
type EffectSet = Set[String]

object EffectSet:
  /** Canonical empty effect set for pure callables. */
  val empty: EffectSet = Set.empty

  /** Renders an effect set for parser/debug output. */
  def render(effects: EffectSet): String =
    if effects.isEmpty then "<pure>"
    else effects.toList.sorted.mkString(", ")
