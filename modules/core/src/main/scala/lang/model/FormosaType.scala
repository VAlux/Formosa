package lang.model

import lang.model.flow.Flow.StructDef

/** Semantic type understood by the parser, flow IR, linker, and code generators.
  *
  * Arrays are fixed-size and homogeneous. They render as `[element: size]` in source and lower to Go fixed arrays.
  * Lists have any length, render as `list<element>` and lower to Go slices that generated code never changes in place.
  */
enum FormosaType(name: String) derives CanEqual:
  case Int32 extends FormosaType("int")
  case Int64 extends FormosaType("long")
  case Float32 extends FormosaType("float")
  case Float64 extends FormosaType("double")
  case String extends FormosaType("string")
  case Bytes extends FormosaType("bytes")
  case Bool extends FormosaType("bool")
  case Unit extends FormosaType("unit")

  /** Finished markup. Only templates and `trustedHtml` create it, so it never holds unescaped user text by accident. */
  case Html extends FormosaType("html")
  case Finite(id: String, variants: Vector[String]) extends FormosaType(id)
  case Named(name: String) extends FormosaType(name)

  /** Generic struct with its types, such as `Pair<int, string>`. After type checking it becomes a [[Named]] struct. */
  case Applied(name: String, args: List[FormosaType])
      extends FormosaType(args.map(_.render).mkString(s"$name<", ", ", ">"))

  /** Type parameter inside a generic declaration. It never reaches later stages. */
  case Param(name: String) extends FormosaType(name)

  /** Type of a function that a flow takes as an input. It never reaches later stages. */
  case Function(inputs: List[FormosaType], output: FormosaType)
      extends FormosaType(inputs.map(_.render).mkString("(", ", ", ") -> ") + output.render)
  case Array(elementType: FormosaType, size: Int) extends FormosaType(s"[${elementType.render}: $size]")
  case ListOf(elementType: FormosaType) extends FormosaType(s"list<${elementType.render}>")

  def render: String = this.name

  override def toString: String = render

object FormosaType:
  /** Builtin scalar types that can pass directly through CLI parsing and Go signatures. */
  val scalarTypes: Set[FormosaType] = Set(Int32, Int64, Float32, Float64, String, Bool, Unit)

  /** Names that a declaration can't take. */
  val builtinNames: Set[String] = (scalarTypes + Bytes + Html).map(_.render)

  /** Returns true when a type tree only references builtin scalars or named types known in the current program. */
  def isKnownType(tpe: FormosaType, knownNamedTypes: Set[String]): Boolean = tpe match
    case Bytes | Html | _: Finite => true
    case _: Param                 => true
    case Function(inputs, output) =>
      (output :: inputs).forall(t => t == Unit || isKnownType(t, knownNamedTypes))
    case Applied(name, args) =>
      knownNamedTypes.contains(name) && args.forall(arg => arg == Unit || isKnownType(arg, knownNamedTypes))
    case Named(name)              => knownNamedTypes.contains(name)
    case Array(elementType, size) => size >= 0 && isKnownType(elementType, knownNamedTypes)
    case ListOf(elementType)      => elementType != Unit && isKnownType(elementType, knownNamedTypes)
    case scalar                   => scalarTypes.contains(scalar)

  /** Stands for a function type where none is allowed. It has no values, and its place already has an error. */
  val misplacedFunction: FormosaType = Function(Nil, Function(Nil, Unit))

  /** The type with other types in place of its parameters. */
  def substitute(tpe: FormosaType, types: Map[String, FormosaType]): FormosaType = tpe match
    case Param(name)          => types.getOrElse(name, tpe)
    case Array(element, size) => Array(substitute(element, types), size)
    case ListOf(element)      => ListOf(substitute(element, types))
    case Applied(name, args)  => Applied(name, args.map(substitute(_, types)))
    case Function(in, out)    => Function(in.map(substitute(_, types)), substitute(out, types))
    case other                => other

  /** Names of the type parameters in a type. */
  def params(tpe: FormosaType): Set[String] = tpe match
    case Param(name)       => Set(name)
    case Array(element, _) => params(element)
    case ListOf(element)   => params(element)
    case Applied(_, args)  => args.flatMap(params).toSet
    case Function(in, out) => (out :: in).flatMap(params).toSet
    case _                 => Set.empty

  /** Returns true when the type tree or any reachable named struct field uses the builtin `bytes` type. */
  def containsBytes(
      tpe: FormosaType,
      structMap: Map[String, StructDef],
      visited: Set[String] = Set.empty
  ): Boolean = tpe match
    case Bytes                 => true
    case Array(elementType, _) => containsBytes(elementType, structMap, visited)
    case ListOf(elementType)   => containsBytes(elementType, structMap, visited)
    case Named(name) if !visited.contains(name) =>
      structMap.get(name).exists(_.fields.exists(field => containsBytes(field.tpe, structMap, visited + name)))
    case _ => false

  /** Returns true when a value of this type holds `html` at any depth. */
  def containsHtml(tpe: FormosaType, structMap: Map[String, StructDef]): Boolean = tpe match
    case Html                  => true
    case Array(elementType, _) => containsHtml(elementType, structMap)
    case ListOf(elementType)   => containsHtml(elementType, structMap)
    case Named(name)           => structMap.get(name).exists(_.fields.exists(f => containsHtml(f.tpe, structMap)))
    case _                     => false

  /** Returns true when a value of this type holds a list at any depth. */
  def containsList(tpe: FormosaType, structMap: Map[String, StructDef]): Boolean = tpe match
    case ListOf(_)             => true
    case Array(elementType, _) => containsList(elementType, structMap)
    case Named(name)           => structMap.get(name).exists(_.fields.exists(f => containsList(f.tpe, structMap)))
    case _                     => false

  /** Returns true when any of the provided types references `bytes` directly or through named structs. */
  def containsBytes(types: Iterable[FormosaType], structMap: Map[String, StructDef]): Boolean =
    types.exists(containsBytes(_, structMap))

  /** Collects every array type nested inside a type tree, including the outer array itself. */
  def collectArrayTypes(tpe: FormosaType): Set[FormosaType.Array] = tpe match
    case arr @ Array(elementType, _) => collectArrayTypes(elementType) + arr
    case ListOf(elementType)         => collectArrayTypes(elementType)
    case _                           => Set.empty

  /** Collects distinct array types referenced by a set of ports, struct fields, or inferred temporaries. */
  def collectArrayTypes(types: Iterable[FormosaType]): Set[FormosaType.Array] =
    types.flatMap(collectArrayTypes).toSet
