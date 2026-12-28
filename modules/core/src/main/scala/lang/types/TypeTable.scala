package lang.types

import lang.model.FormosaType.*
import lang.model.flow.Flow.StructDef
import lang.model.{FormosaType, Port}

final case class Signature(inputs: List[Port], output: Port)

/** Every declared type and callable of a program after imports are merged. The checker never changes it. */
final class TypeTable(
    enums: Map[String, Finite],
    val structs: Map[String, StructDef],
    signatures: Map[String, Signature]
):
  def callable(name: String): Option[Signature] = signatures.get(name)

  def domain(name: String): Option[Finite] = enums.get(name)

  /** The type with the names of enums replaced by their domains. */
  def resolve(tpe: FormosaType): FormosaType = tpe match
    case Named(id)            => enums.getOrElse(id, tpe)
    case Array(element, size) => Array(resolve(element), size)
    case ListOf(element)      => ListOf(resolve(element))
    case other                => other

  /** Name of the first type in `tpe` that has no declaration. */
  def undeclared(tpe: FormosaType): Option[String] = tpe match
    case Named(id)         => Option.unless(structs.contains(id) || enums.contains(id))(id)
    case Array(element, _) => undeclared(element)
    case ListOf(element)   => undeclared(element)
    case _                 => None
