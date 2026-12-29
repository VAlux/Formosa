package lang.model

import shared.Show

/** Runtime-backed callable supplied by the backend.
  *
  * Builtins let the language expose abstract operations such as time, randomness, or terminal I/O while the linker emits
  * the needed standard-library-backed runtime family.
  *
  * @param runtimeFamily
  *   runtime family inferred from the first segment of each declared effect (e.g. `time` from `time.sleep`); all
  *   effects on a single builtin must share the same family prefix
  * @param declaredEffects
  *   effect capabilities required by this builtin
  */
final case class BuiltinDef(
    name: String,
    inputs: List[Port],
    output: Port,
    description: String,
    runtimeFamily: String,
    declaredEffects: EffectSet
):
  /** Builtins always use their declared effect contract. */
  def effectiveEffects: EffectSet = declaredEffects

object BuiltinDef:
  given Show[BuiltinDef] with
    extension (builtin: BuiltinDef)
      override def show(): String =
        s"""BuiltinDef(
           |  name=${builtin.name},
           |  inputs=${builtin.inputs},
           |  output=${builtin.output},
           |  runtimeFamily=${builtin.runtimeFamily},
           |  effects=${EffectSet.render(builtin.declaredEffects)},
           |  description=${builtin.description}
           |)""".stripMargin
