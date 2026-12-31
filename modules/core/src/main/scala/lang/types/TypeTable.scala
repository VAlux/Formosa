package lang.types

import lang.model.FormosaType.*
import lang.model.flow.Flow.StructDef
import lang.model.flow.FlowOperator
import lang.model.{FormosaType, Port}
import lang.types.TypeError.numeric

final case class Signature(inputs: List[Port], output: Port, params: List[String] = Nil):
  /** Whether each call uses its own copy of the flow. */
  def isTemplate: Boolean = params.nonEmpty || inputs.exists(_.tpe.isInstanceOf[Function])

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
    structs: Map[String, StructDef],
    signatures: Map[String, Signature],
    view: ModuleView = ModuleView()
):
  def seenBy(file: ModuleView): TypeTable = TypeTable(enums, structs, signatures, file)

  /** Structs that a literal without a type can mean. */
  lazy val literalStructs: List[StructDef] = structs.values.filter(s => view.plain(s.name)).toList.sortBy(_.name)

  /** The definition of a struct type, with its types in place of the parameters. */
  def struct(tpe: FormosaType): Option[StructDef] = tpe match
    case Named(id) => structs.get(id).filter(_.params.isEmpty)
    case Applied(id, args) =>
      structs.get(id).filter(_.params.size == args.size).map { s =>
        val types = s.params.zip(args).toMap
        StructDef(tpe.render, s.fields.map(f => f.copy(tpe = FormosaType.substitute(f.tpe, types))))
      }
    case _ => None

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
    case Applied(name, args)  => Applied(name, args.map(resolve))
    case Function(in, out)    => Function(in.map(resolve), resolve(out))
    case other                => other

  /** Whether `==` accepts the type. A struct, array or list is compared by everything in it. */
  def equatable(tpe: FormosaType): Boolean = tpe match
    case Bytes | Unit      => false
    case Array(element, _) => equatable(element)
    case ListOf(element)   => equatable(element)
    case _                 => struct(tpe).forall(_.fields.forall(f => equatable(resolve(f.tpe))))

  /** Whether values of the type can be used this way. A type parameter allows everything here, because each call checks
    * the type that it stands for.
    */
  def supports(tpe: FormosaType, use: Use): Boolean = (tpe, use) match
    case (_: Param, _)                          => true
    case (_, Use.Operator(op)) if op.equality   => equatable(tpe)
    case (_, Use.Operator(op))                  => op.resultType(tpe).isRight
    case (_, Use.SortKey)                       => FlowOperator.Lt.resultType(tpe).isRight
    case (_, Use.Text)                          => numeric(tpe) || tpe == Bool || tpe == FormosaType.String
    case (_, Use.Negate | Use.WholeNumber)      => numeric(tpe)

  /** Name of the first type in `tpe` that has no declaration. */
  def undeclared(tpe: FormosaType): Option[String] = tpe match
    case Named(id)         => Option.unless(structs.contains(id) || enums.contains(id))(id)
    case Array(element, _) => undeclared(element)
    case ListOf(element)   => undeclared(element)
    case Applied(id, args) => if structs.contains(id) then args.flatMap(undeclared).headOption else Some(id)
    case Function(in, out) => (out :: in).flatMap(undeclared).headOption
    case _                 => None

  /** Whether a declared type has the right number of types and holds no `unit`. The name resolver reports the rest. */
  def complete(tpe: FormosaType): Boolean = tpe match
    case Named(id)         => structs.get(id).forall(_.params.isEmpty)
    case Array(element, _) => complete(element)
    case ListOf(element)   => complete(element)
    case Applied(_, args)  => struct(tpe).isDefined && args.forall(a => a != Unit && complete(a))
    case Function(in, out) => in.forall(t => t != Unit && complete(t)) && !out.isInstanceOf[Function] && complete(out)
    case _                 => true
