package lang.compiler

import _root_.backend.go.GoBackend
import lang.*
import testsupport.TestSupport.*
import versioning.Fingerprint.hash
import versioning.cas.BlockDigests

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*

/** Digests of the blocks, flows and tests in every example and library file. A change here makes people implement
  * unchanged blocks again. After an intended change, record new values with FORMOSA_UPDATE_GOLDEN=1.
  */
class CheckerGoldenSuite extends munit.FunSuite:
  private val stdlib = Path.of("modules/core/src/main/resources/stdlib")
  private val golden = Path.of("modules/backend-go/src/test/resources/golden")
  private val expected = golden.resolve("programs.tsv")

  private def sources(root: Path): List[Path] =
    val files = Files.walk(root)
    try files.iterator.asScala.filter(_.toString.endsWith(".fz")).toList.sortBy(_.toString)
    finally files.close()

  private def entries(file: Path): List[String] =
    val source =
      if file.startsWith(stdlib) then ImportSource.fromStdlib(stdlib.relativize(file).toString)
      else ImportSource.fromFile(file)
    val raw = unwrap(ImportResolver.mergedSource(source))
    val program = unwrap(ImportResolver.load(source))
    def row(kind: String, name: String, value: String) = s"$kind\t$name\t${value.take(16)}"

    val surface = raw.rawFlows.map(f => row("raw", f.name, hash(f)))
    val blocks = program.blocks.flatMap { b =>
      row("digest", b.name, BlockDigests.defDigest(b, program.structs, GoBackend)) ::
        b.tests.map(t => row("test", s"${b.name}/${t.name}", hash(t.statements)))
    }
    val flows = program.flows.flatMap { f =>
      row("body", f.name, hash(f.statements)) ::
        f.tests.map(t => row("test", s"${f.name}/${t.name}", hash(t.statements)))
    }
    surface ++ blocks ++ flows

  test("digests and fingerprints stay the same"):
    val files = sources(Path.of("examples")) ++ sources(stdlib) :+ golden.resolve("features.fz")
    val actual = files.flatMap(entries).distinct.sorted
    if sys.env.contains("FORMOSA_UPDATE_GOLDEN") then Files.write(expected, actual.asJava)
    val recorded = Files.readAllLines(expected).asScala.toList
    val changed = actual.diff(recorded).map("now " + _) ++ recorded.diff(actual).map("was " + _)
    assert(changed.isEmpty, changed.sorted.mkString("\n", "\n", ""))
