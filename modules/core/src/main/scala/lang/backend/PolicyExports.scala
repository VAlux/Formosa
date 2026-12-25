package lang.backend

import lang.*
import versioning.Fingerprint.{digest, hash}
import versioning.cas.{BlockOrigin, BlockDigests, CasRepository, PortablePins}
import ujson.{Arr, Obj, Value}

import java.nio.file.{Files, LinkOption, Path, StandardCopyOption}
import java.util.Locale
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scala.util.control.NonFatal

final case class ExportIdentity(backend: String, root: String, name: String, digest: String, replaced: Option[String])

/** A freshly rendered or fully re-inspected export. Only publish runs backend tools. */
final class PolicyBundle private[backend] (
    val request: ExportRequest,
    val identity: ExportIdentity,
    val exporter: PolicyExporter,
    val pins: PortablePins,
    private[backend] val sources: ExportSources,
    private[backend] val metadata: List[GeneratedFile],
    private[backend] val lock: Obj
):
  def selection: PolicySelection = request.selection

object PolicyExports:
  private val Lock = "formosa.lock.json"
  private val Cache = "_formosa"
  private val Replacement = s"$Cache/replacement.txt"
  private val Schema = 1

  private def attempt[A](op: => Result[A]): Result[A] =
    try op
    catch case NonFatal(e) => Result.failure(DiagnosticDomain.compiling, s"Policy export: ${reason(e)}")

  /** Drop the prefix that Predef.require adds to every message. */
  def reason(error: Throwable): String =
    Option(error.getMessage).getOrElse(error.toString).stripPrefix("requirement failed: ")

  /** Select local pins. Unpinned standard library blocks use the backend's bundled code, as application builds do. */
  def prepare(
      program: ProgramDef, backend: LanguageBackend, cache: Path, root: String, name: String,
      replacement: Option[(String, GeneratedFile)]
  ): Result[PolicyBundle] =
    assemble(program, backend, cache, root, name, replacement) { block =>
      backend.stdlib.tryLoadBlock(block, program.structs).map(_.artifact)
    }

  private def exporterOf(backend: LanguageBackend): PolicyExporter =
    backend.policyExporter.getOrElse(sys.error(s"Backend '${backend.id.value}' does not support policy exports"))

  private def version(backend: LanguageBackend): Obj =
    val exporter = exporterOf(backend)
    Obj("backend" -> backend.id.value, "format" -> exporter.formatVersion, "lowering" -> exporter.loweringVersion)

  private def assemble(
      program: ProgramDef, backend: LanguageBackend, cache: Path, root: String, name: String,
      replacement: Option[(String, GeneratedFile)]
  )(bundled: BlockDef => Option[GeneratedArtifact]): Result[PolicyBundle] = attempt {
    val id = backend.id.value
    val exporter = exporterOf(backend)
    val replaced = replacement.map(_._1)
    val file = replacement.map(_._2)
    file.foreach(f => require(safe(f.path) && !f.path.contains('/'), "Invalid replacement filename"))
    for
      selection <- PolicySelection.resolve(program, root, replaced)
      definitions = selection.withTests.blocks.filterNot(b => replaced.contains(b.name))
      pinned <- CasRepository(cache).portable(backend, definitions.map { b =>
        b -> BlockDigests.defDigest(b, program.structs, backend)
      }, bundled)
      request = ExportRequest(name, selection, pinned.artifacts, file)
      sources <- exporter.render(request)
    yield
      val metadata = pinned.files.map(f => f.copy(path = s"$Cache/${f.path}")) ++
        file.toList.map(f => f.copy(path = Replacement))
      val output = sources.release ++ sources.tests
      require(sources.release.nonEmpty, "Empty export")
      require(output.forall(f => !Set(Lock, Cache)(f.path.takeWhile(_ != '/').toLowerCase(Locale.ROOT))),
        "Reserved export path")
      inventory(output ++ metadata)
      val release = inventory(sources.release)
      val target = version(backend)
      val ref = digest(Arr(target, name, root, release).render())
      val identity = ExportIdentity(id, root, name, ref, replaced)
      val examples = selection.examples.map { (owner, test) =>
        Obj("owner" -> owner, "name" -> test.name, "passed" -> true)
      }
      val lock = Obj(
        "schemaVersion" -> Schema, "target" -> target, "root" -> root, "name" -> name,
        "replacement" -> replacement.fold[Value](ujson.Null) { (owner, input) =>
          Obj("owner" -> owner, "file" -> input.path)
        },
        "declarations" -> declarations(selection, pinned.origins),
        "release" -> ref, "files" -> release, "evidence" -> inventory(metadata),
        "receipt" -> Obj("release" -> ref, "tests" -> digest(inventory(sources.tests).render()),
          "examples" -> Arr.from(examples))
      )
      new PolicyBundle(request, identity, exporter, pinned, sources, metadata, lock)
  }

  private def declarations(selection: PolicySelection, origins: Map[String, BlockOrigin]): Obj =
    val p = selection.withTests
    val items = p.flows.map { f =>
      (f.name, "flow", f.inputs, f.output, f.contract, hash(f.statements), f.tests)
    } ++ p.blocks.map { b =>
      (b.name, if origins.get(b.name).contains(BlockOrigin.Supplied) then BlockOrigin.Supplied.id else "pin", b.inputs, b.output, b.contract, hash(b.effectivePromptTemplate.canonical), b.tests)
    }
    val calls = items.sortBy(_._1).map { (name, origin, in, out, contract, body, tests) =>
      name -> Obj(
        "origin" -> (if selection.replaced.contains(name) then "replacement" else origin),
        "inputs" -> Arr.from(in.map(port => Obj("name" -> port.name, "type" -> port.tpe.render))),
        "output" -> Obj("name" -> out.name, "type" -> out.tpe.render),
        "contract" -> hash(contract), "body" -> body, "tests" -> hash(tests)
      )
    }
    Obj("callables" -> Obj.from(calls), "enums" -> Obj.from(p.enums.map(e => e.id -> Arr.from(e.variants))))

  /** Never consult local pins when restoring or reporting. Check disk contents and regenerate from source. */
  def open(
      program: ProgramDef, directory: Path, resolve: String => Result[LanguageBackend]
  ): Result[PolicyBundle] = attempt {
    val saved = readOwned(directory)
    val target = saved("target")
    val replacement = Option.unless(saved("replacement").isNull) {
      val item = saved("replacement")
      item("owner").str -> GeneratedFile(item("file").str, Files.readString(directory.resolve(Replacement)))
    }
    for
      backend <- resolve(target("backend").str)
      current = version(backend)
      _ = require(current == target, s"Incompatible export: saved with $target, this build provides $current")
      cache = directory.resolve(Cache)
      bundle <- assemble(program, backend, cache, saved("root").str, saved("name").str, replacement)(_ => None)
    yield
      for kind <- List("callables", "enums") do
        same(saved("declarations")(kind), bundle.lock("declarations")(kind), s"Stale export. Changed Formosa $kind")
      same(saved("files"), bundle.lock("files"), "Stale export. Generated files no longer match")
      same(saved, bundle.lock, "Invalid export lock. Unexpected values for")
      bundle
  }

  private def same(expected: Value, actual: Value, message: String): Unit =
    val (a, b) = (expected.obj, actual.obj)
    val changed = (a.keySet ++ b.keySet).filter(k => a.get(k) != b.get(k)).toList.sorted
    require(changed.isEmpty, s"$message: ${changed.mkString(", ")}")

  private def safe(path: String): Boolean =
    path.nonEmpty && !path.contains('\\') && !Path.of(path).isAbsolute &&
      path.split("/", -1).forall(part => part.nonEmpty && part != "." && part != "..")

  private def inventory(files: List[GeneratedFile]): Obj =
    val paths = files.map(_.path)
    require(paths.forall(safe), "Unsafe file path in export")
    require(paths.map(_.toLowerCase(Locale.ROOT)).distinct.size == paths.size, "Duplicate export file")
    Obj.from(files.sortBy(_.path).map(f => f.path -> ujson.Str(digest(f.content))))

  private def walk(directory: Path): List[Path] =
    Using.resource(Files.walk(directory))(_.iterator.asScala.toList)

  private def diskFiles(directory: Path): List[GeneratedFile] =
    val all = walk(directory)
    require(all.forall(p => !Files.isSymbolicLink(p) && (Files.isRegularFile(p) || Files.isDirectory(p))),
      "Symlinks and special files are not allowed in exports")
    val parents = all.iterator.map(_.getParent).toSet
    require(all.forall(p => p == directory || parents(p) || Files.isRegularFile(p)),
      "Unlisted empty directory in export")
    all.filter(Files.isRegularFile(_)).map { path =>
      GeneratedFile(directory.relativize(path).iterator.asScala.mkString("/"), Files.readString(path))
    }

  private def readOwned(directory: Path): Value =
    val path = directory.resolve(Lock)
    require(!Files.isSymbolicLink(directory) && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS),
      s"Missing export lock at '$path'. Refusing an unmanaged directory")
    val lock = ujson.read(Files.readString(path))
    require(lock("schemaVersion").num == Schema && lock("files").obj.nonEmpty, "Unsupported export lock")
    val ref = digest(Arr(lock("target"), lock("name"), lock("root"), lock("files")).render())
    require(lock("release").str == ref && lock("receipt")("release").str == ref, "Invalid export release digest")
    val files = diskFiles(directory).filterNot(_.path == Lock)
    val (metadata, release) = files.partition(_.path.startsWith(s"$Cache/"))
    same(lock("files"), inventory(release), "Changed, missing or unlisted export files")
    same(lock("evidence"), inventory(metadata), "Changed, missing or unlisted export evidence")
    lock

  private def write(directory: Path, files: List[GeneratedFile]): Unit =
    files.foreach { file =>
      val path = directory.resolve(file.path)
      Files.createDirectories(path.getParent)
      Files.writeString(path, file.content)
    }

  private def clean(directory: Path): Unit =
    if Files.exists(directory) then walk(directory).reverse.foreach(Files.deleteIfExists(_))

  def publish(bundle: PolicyBundle, destination: Path): Result[Unit] = attempt {
    val out = destination.toAbsolutePath.normalize()
    val parent = Files.createDirectories(out.getParent)
    def existing = Files.exists(out, LinkOption.NOFOLLOW_LINKS)
    val previous = Option.when(existing)(readOwned(out))
    // A temporary directory would publish the package with owner-only permissions.
    val stage = Files.createDirectory(parent.resolve(s".formosa-stage-${java.util.UUID.randomUUID()}"))
    try
      val files = bundle.sources.release ++ bundle.sources.tests
      write(stage, files)
      bundle.exporter.check(bundle.request, stage).map { results =>
        val expected = bundle.selection.examples.map((name, test) => ExampleResult(name, test.name, true))
        require(expected.distinct == expected && results.sortBy(r => (r.owner, r.name)) == expected,
          "Missing, duplicate or failed policy examples")
        require(inventory(diskFiles(stage)) == inventory(files), "Backend changed staged files")
        bundle.sources.tests.foreach(f => Files.delete(stage.resolve(f.path)))
        walk(stage).reverse.filter(p => p != stage && Files.isDirectory(p)).foreach { dir =>
          if Using.resource(Files.list(dir))(_.findAny.isEmpty) then Files.delete(dir)
        }
        write(stage, bundle.metadata :+ GeneratedFile(Lock, bundle.lock.render(2)))
        readOwned(stage)
        require(previous == Option.when(existing)(readOwned(out)), "Output changed during export")
        if previous.isEmpty then Files.move(stage, out)
        else
          val backup = stage.resolveSibling(stage.getFileName.toString + ".previous")
          Files.move(out, backup, StandardCopyOption.ATOMIC_MOVE)
          try Files.move(stage, out, StandardCopyOption.ATOMIC_MOVE)
          catch case NonFatal(e) =>
            Files.move(backup, out, StandardCopyOption.ATOMIC_MOVE)
            throw e
          clean(backup)
        ()
      }
    finally clean(stage)
  }
