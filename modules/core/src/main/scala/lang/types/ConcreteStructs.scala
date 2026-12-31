package lang.types

import lang.model.FormosaType
import lang.model.FormosaType.*
import lang.model.flow.Flow.StructDef

import scala.collection.mutable

/** Makes one struct for each set of type arguments that a program uses. `Pair<int, string>` becomes an ordinary struct
  * with this name, so later stages need to know nothing about type parameters.
  *
  * @param declared
  *   structs as written, with and without parameters
  */
final class ConcreteStructs(declared: List[StructDef], enums: Set[String]):
  private val (generic, plain) = declared.partition(_.params.nonEmpty)
  private val definitions = generic.map(s => s.name -> s).toMap
  private val plainNames = plain.map(_.name).toSet
  private val made = mutable.LinkedHashMap.empty[String, StructDef]

  /** Structs without type parameters, in the order of the source. */
  val simple: List[StructDef] = plain.map(s => s.copy(fields = s.fields.map(f => f.copy(tpe = concrete(f.tpe)))))

  def copies: List[StructDef] = made.values.toList

  /** The type with a plain name in place of every generic struct. */
  def concrete(tpe: FormosaType): FormosaType = tpe match
    case Array(element, size) => Array(concrete(element), size)
    case ListOf(element)      => ListOf(concrete(element))
    case Function(in, out)    => Function(in.map(concrete), concrete(out))
    case Applied(name, args)  => copy(name, args.map(concrete))
    case Named(name) if definitions.contains(name) =>
      // The missing types have their own error.
      made.getOrElseUpdate(name, StructDef(name, Nil))
      tpe
    case other => other

  private def copy(name: String, args: List[FormosaType]): FormosaType =
    val full = Applied(name, args).render
    if !made.contains(full) then
      definitions.get(name) match
        case Some(definition) if definition.params.size != args.size => made(full) = StructDef(full, Nil)
        case Some(definition) if args.forall(known) =>
          val types = definition.params.zip(args).toMap
          // Holds the place in the order of discovery. Structs form no cycles, so nothing reads it early.
          made(full) = StructDef(full, Nil)
          val fields = definition.fields.map(f => f.copy(tpe = concrete(FormosaType.substitute(f.tpe, types))))
          made(full) = StructDef(full, fields)
        case None if plainNames(name) || enums(name) => made(full) = StructDef(full, Nil)
        case _                                       => ()
    Named(full)

  private def known(tpe: FormosaType): Boolean =
    FormosaType.isKnownType(tpe, plainNames ++ enums ++ made.keySet)
