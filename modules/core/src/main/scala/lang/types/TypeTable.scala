package lang.types

import lang.model.FormosaType.*
import lang.model.flow.Flow.StructDef
import lang.model.{FormosaType, Port}

final case class Signature(inputs: List[Port], output: Port)

/** How one source file sees the modules of a program.
  *
  * @param plain
  *   whether the file can use a struct, given by its full name, without a module prefix
  * @param modules
  *   public callables and types of each imported module
  */
final case class ModuleView(plain: String => Boolean = _ => true, modules: Map[String, Set[String]] = Map.empty)

/** Every declared type and callable of a program after imports are merged, by full name. The checker never changes it.
  */
final class TypeTable(
    enums: Map[String, Finite],
    val structs: Map[String, StructDef],
    signatures: Map[String, Signature],
    view: ModuleView = ModuleView()
):
  def seenBy(file: ModuleView): TypeTable = TypeTable(enums, structs, signatures, file)

  /** Structs that a literal without a type can mean. */
  lazy val literalStructs: List[StructDef] = structs.values.filter(s => view.plain(s.name)).toList.sortBy(_.name)

  /** Structs with these fields in imported modules. A literal needs a written type to use them. */
  def moduleStructs(fields: Set[String]): List[String] =
    structs.values
      .filter { s =>
        val (module, name) = s.name.splitAt(s.name.lastIndexOf('.').max(0))
        !view.plain(s.name) && view.modules.get(module).exists(_(name.drop(1))) && s.fields.map(_.name).toSet == fields
      }
      .map(_.name)
      .toList
      .sorted

  def isModule(name: String): Boolean = view.modules.contains(name)

  /** Names with a prefix that `name` could stand for. */
  def suggestions(name: String): List[String] =
    view.modules.toList.collect { case (module, names) if names(name) => s"$module.$name" }.sorted

  def callable(name: String): Option[Signature] = signatures.get(name)

  def domain(name: String): Option[Finite] = enums.get(name)

  /** The type with the names of enums replaced by their domains. */
  def resolve(tpe: FormosaType): FormosaType = tpe match
    case Named(id)            => enums.getOrElse(id, tpe)
    case Array(element, size) => Array(resolve(element), size)
    case ListOf(element)      => ListOf(resolve(element))
    case other                => other

  /** Whether `==` accepts the type. A struct, array or list is compared by everything in it. */
  def equatable(tpe: FormosaType): Boolean = tpe match
    case Bytes | Unit      => false
    case Array(element, _) => equatable(element)
    case ListOf(element)   => equatable(element)
    case Named(id)         => structs.get(id).forall(_.fields.forall(f => equatable(resolve(f.tpe))))
    case _                 => true

  /** Name of the first type in `tpe` that has no declaration. */
  def undeclared(tpe: FormosaType): Option[String] = tpe match
    case Named(id)         => Option.unless(structs.contains(id) || enums.contains(id))(id)
    case Array(element, _) => undeclared(element)
    case ListOf(element)   => undeclared(element)
    case _                 => None
