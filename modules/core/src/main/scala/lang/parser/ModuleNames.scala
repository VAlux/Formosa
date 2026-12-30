package lang.parser

import lang.SourceRef
import lang.model.{DeriveFormat, FormosaType}
import lang.types.ModuleView

import scala.collection.mutable

private[lang] enum NameKind derives CanEqual:
  case Callable, Type, Constant

/** Names that a source file declares, as they are written there. */
private[lang] final case class DeclaredNames(
    callables: Set[String] = Set.empty,
    types: Set[String] = Set.empty,
    constants: Set[String] = Set.empty,
    hidden: Set[String] = Set.empty
):
  def of(kind: NameKind): Set[String] = kind match
    case NameKind.Callable => callables
    case NameKind.Type     => types
    case NameKind.Constant => constants

private[lang] final case class ModuleHeader(name: String, source: SourceRef)

/** A source file and what it adds to the program. The import resolver fills in `imports` with the paths of the files.
  */
private[lang] final case class RawFile(
    path: String,
    module: Option[ModuleHeader],
    names: DeclaredNames,
    imports: List[String] = Nil
)

private[lang] object ModuleNames:
  /** The prefix of `strings.length`, or `None` for a name without one. */
  def moduleOf(name: String): Option[String] = Option(name.lastIndexOf('.')).filter(_ > 0).map(name.take)

  def declared(raw: RawProgramDef, hidden: Set[String]): DeclaredNames =
    val results = raw.derives.filter(_.decoderName.isDefined).flatMap { derive =>
      DeriveFormat.byToken(derive.format).map(_.resultTypeName(derive.targetType))
    }
    DeclaredNames(
      callables = (raw.staticAssets.map(_.name) ++ raw.builtins.map(_.name) ++ raw.rawFlows.map(_.name) ++
        raw.assets.map(_.name) ++ raw.derives.flatMap(_.generatedNames)).filterNot(isMain).toSet,
      types = (raw.structs.map(_.name) ++ raw.enums.map(_.id) ++ results).toSet,
      constants = raw.constants.map(_.name).toSet,
      hidden = hidden
    )

  private def isMain(name: String): Boolean = name.equalsIgnoreCase("Main")

  /** Puts the module in front of every name that the file declares. `Main` starts a program, so it stays as it is.
    * References are resolved later, because they can lead to other files.
    */
  def qualify(raw: RawProgramDef, module: String): RawProgramDef =
    def full(name: String): String = if isMain(name) then name else s"$module.$name"
    def keys(values: Map[String, SourceRef]) = values.map((name, source) => full(name) -> source)
    raw.copy(
      structs = raw.structs.map(s => s.copy(name = full(s.name))),
      staticAssets = raw.staticAssets.map(a => a.copy(name = full(a.name))),
      builtins = raw.builtins.map(b => b.copy(name = full(b.name))),
      rawFlows = raw.rawFlows.map(f => f.copy(name = full(f.name))),
      assets = raw.assets.map(a => a.copy(name = full(a.name))),
      derives = raw.derives.map { d =>
        d.copy(
          targetType = full(d.targetType),
          encoderName = full(d.encoderName),
          decoderName = d.decoderName.map(full)
        )
      },
      sources = raw.sources.copy(
        structs = keys(raw.sources.structs),
        staticAssets = keys(raw.sources.staticAssets),
        builtins = keys(raw.sources.builtins),
        generatedCallables = keys(raw.sources.generatedCallables),
        flows = keys(raw.sources.flows),
        tests = raw.sources.tests.map { case ((owner, test), source) => (full(owner), test) -> source },
        enums = keys(raw.sources.enums),
        contents = keys(raw.sources.contents)
      ),
      enums = raw.enums.map(e => FormosaType.Finite(full(e.id), e.variants)),
      constants = raw.constants.map(c => c.copy(name = full(c.name)))
    )

/** Full name of a declaration, and the reason why the file can't use it. A name that nothing declares has no reason
  * here, because the type checker reports it.
  */
private[parser] final case class ResolvedName(full: String, problem: Option[String] = None)

/** Clash between a declaration and the name of a module. */
private[parser] final case class ModuleClash(name: String, kind: NameKind, message: String)

/** The files of a program after imports are merged. */
private[parser] final class ModuleTable(files: List[RawFile]):
  private val byPath = files.map(f => f.path -> f).toMap
  private val modules = files.flatMap(f => f.module.map(_.name -> f)).toMap
  private val scopes = mutable.Map.empty[String, NameScope]
  private val outside = RawFile("", None, DeclaredNames())

  val unnamed: List[RawFile] = files.filter(_.module.isEmpty)

  def file(path: String): Option[RawFile] = byPath.get(path)

  def module(name: String): Option[RawFile] = modules.get(name)

  /** What the file that contains `source` can name. */
  def scope(source: Option[SourceRef]): NameScope =
    val path = source.fold("")(_.path)
    scopes.getOrElseUpdate(path, NameScope(byPath.getOrElse(path, outside), this))

  /** These rules look only at module names, so a new declaration in a module can't break a program that imports it. */
  def clashes: List[ModuleClash] =
    val types = files.flatMap { file =>
      val visible = NameScope(file, this).modules
      val plain = if file.module.isDefined then file.names.types else unnamed.flatMap(_.names.types).toSet
      plain.filter(visible.contains).toList.sorted.map { name =>
        val full = file.module.fold(name)(m => s"${m.name}.$name")
        ModuleClash(full, NameKind.Type, s"Type '$name' has the same name as the module in ${visible(name).path}")
      }
    }
    // Generated code joins both parts of `strings.length` with an underscore. Module names contain none.
    val reserved = for
      file <- unnamed
      kind <- List(NameKind.Callable, NameKind.Type)
      name <- file.names.of(kind).toList.sorted if name.contains('_')
      prefix = name.takeWhile(_ != '_')
      module <- modules.get(prefix.take(1).toLowerCase + prefix.drop(1))
    yield
      val owner = s"the module '${module.module.get.name}' in ${module.path}"
      ModuleClash(name, kind, s"'$name' starts with '${prefix}_', which is reserved for $owner")
    (types ++ reserved).distinct

/** What one file can name.
  *
  *   - A file without a module name uses everything in the shared namespace, even without importing it.
  *   - A module uses its own names, and the shared names of the files that it imports.
  *   - Both use the modules that they import, directly or through files without a module name.
  */
private[parser] final class NameScope(file: RawFile, table: ModuleTable):
  private val own = file.module.map(_.name)

  private val imported: List[RawFile] =
    val seen = mutable.LinkedHashSet.empty[String]
    def visit(path: String): Unit =
      if seen.add(path) then table.file(path).filter(_.module.isEmpty).foreach(_.imports.foreach(visit))
    file.imports.foreach(visit)
    seen.toList.flatMap(table.file)

  /** Modules that can be used as a prefix. */
  val modules: Map[String, RawFile] = (file :: imported).flatMap(f => f.module.map(_.name -> f)).toMap

  private val shared: List[RawFile] = if own.isEmpty then table.unnamed else imported.filter(_.module.isEmpty)

  /** Whether the program contains the module. [[resolve]] explains if the file has to import it first. */
  def isModule(name: String): Boolean = table.module(name).isDefined

  /** Resolves a name as written, with or without a prefix. */
  def resolve(kind: NameKind, written: String): ResolvedName = ModuleNames.moduleOf(written) match
    case Some(module) => member(kind, module, written.drop(module.length + 1))
    case None         => plain(kind, written)

  def declares(kind: NameKind, name: String): Boolean =
    file.names.of(kind)(name) || shared.exists(_.names.of(kind)(name))

  private def plain(kind: NameKind, name: String): ResolvedName =
    if own.isDefined && file.names.of(kind)(name) then ResolvedName(s"${own.get}.$name")
    else
      val problem = table.unnamed.find(_.names.of(kind)(name)).flatMap { owner =>
        if !shared.contains(owner) then Some(s"'$name' is not imported here. Import ${owner.path}")
        else hidden(owner, name, name)
      }
      ResolvedName(name, problem)

  private def member(kind: NameKind, module: String, name: String): ResolvedName =
    val full = s"$module.$name"
    val problem = table.module(module).flatMap { owner =>
      if !modules.contains(module) then Some(s"The module '$module' is not imported here. Import ${owner.path}")
      else hidden(owner, name, full)
    }
    ResolvedName(full, problem)

  private def hidden(owner: RawFile, name: String, full: String): Option[String] =
    Option.when(owner.path != file.path && owner.names.hidden(name))(s"'$full' is private to ${owner.path}")

  /** Every way to write the declarations in `values` in this file. A local name in `bound` hides a module. */
  def spellings[A](kind: NameKind, values: Map[String, A], bound: Set[String]): Map[String, A] =
    val short = shared.flatMap(_.names.of(kind)).map(name => name -> name) ++
      own.toList.flatMap(module => file.names.of(kind).map(name => name -> s"$module.$name"))
    val prefixed = modules.toList.filterNot((module, _) => bound(module)).flatMap { (module, owner) =>
      owner.names.of(kind).map(name => s"$module.$name" -> s"$module.$name")
    }
    (short ++ prefixed).flatMap((written, full) => values.get(full).map(written -> _)).toMap

  /** A struct literal without a type means a struct that needs no prefix. A new struct in a module therefore can't make
    * a literal in another file ambiguous.
    */
  val view: ModuleView =
    val types = shared.flatMap(_.names.types).toSet
    ModuleView(
      full => ModuleNames.moduleOf(full).fold(own.isEmpty || types(full))(own.contains),
      modules.map((name, owner) => name -> (owner.names.callables ++ owner.names.types -- owner.names.hidden))
    )
