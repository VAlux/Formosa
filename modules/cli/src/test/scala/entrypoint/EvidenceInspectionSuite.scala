package entrypoint

import backend.go.GoBackend
import lang.{Block, ProgramDef}
import lang.parser.Parser
import lang.verification.{BlockImplementation, EvidenceState}
import testsupport.TestSupport.*
import verification.smt.Z3Verifier
import versioning.cas.{BlockStorage, CasRepository, ProofContext}

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.Using

private object ReportFixtures:
  val clamp = "examples/verified-clamp.fz"

  def withCache(body: Path => Unit): Unit =
    val root = Files.createTempDirectory("formosa-report-")
    try body(root)
    finally
      val files = Using.resource(Files.walk(root))(_.iterator.asScala.toList)
      files.reverse.foreach(Files.deleteIfExists(_))

  def fixture(block: lang.BlockDef, content: String): Block =
    Block(block, lang.backend.GeneratedArtifact.single(GoBackend.id, "block.go", content))

  def storage(root: Path) = new BlockStorage(new CasRepository(root), GoBackend)

  def storeClamp(root: Path, program: ProgramDef): Path =
    val block = program.blocks.head
    val source = "let bounded: int = if x < low then low else x\nreturn if bounded > high then high else bounded"
    val ir = unwrap(BlockImplementation.parse(block, source))
    val artifact = GoBackend.lower(ir).copy(implementation = Some(ir))
    val context = new ProofContext(new Z3Verifier())
    storage(root).storeBlock(Block(block, artifact), program.structs, proofContext = Some(context))
    val backend = root.resolve("backends/go")
    val entry = ujson.read(Files.readString(backend.resolve("lock.json")))("clamp")
    val digest = entry("ref").str.stripPrefix("sha256:")
    backend.resolve(s"sha256/${digest.take(2)}/${digest.slice(2, 4)}/$digest/proofs/${entry("proof").str}.json")

class EvidenceInspectionSuite extends munit.FunSuite:
  import ReportFixtures.*
  import EvidenceState.*

  test("inspection distinguishes changed definitions, contracts and verifier identities from invalid records"):
    withCache { root =>
      val src = Files.readString(Path.of(clamp))
      val program = unwrap(Parser.parseProgramDef(src))
      val cache = storage(root)
      def inspect(text: String = src, seconds: Int = 10) =
        val parsed = unwrap(Parser.parseProgramDef(text))
        val context = new ProofContext(new Z3Verifier(seconds))
        val result = cache.inspectVerified(parsed.blocks.head, parsed.structs, context)
        assertEquals(result.toOption.isDefined, cache.tryLoadVerified(parsed.blocks.head, Nil, context).isDefined)
        assertEquals(result.explanation.isEmpty, result.state == Matching)
        result.state

      assertEquals(inspect(), Missing)
      cache.storeBlock(fixture(program.blocks.head, "ordinary implementation"))
      assertEquals(inspect(), Missing)
      val path = storeClamp(root, program)
      assertEquals(inspect(), Matching)
      assertEquals(inspect(src.replace("inclusive range", "closed interval")), Stale)
      assertEquals(inspect(src.replace("result >= low", "result > low")), Stale)
      assertEquals(inspect(src.replace("result <= 100", "result <= 101")), Matching)
      assertEquals(inspect(seconds = 11), Stale)
      val proof = Files.readString(path)
      Files.writeString(path, proof.replace("passed", "broken"))
      assertEquals(inspect(), Corrupt)
      Files.writeString(path, proof)
      val artifact = path.getParent.getParent.resolve("files/clamp.go")
      Files.writeString(artifact, "modified")
      assertEquals(inspect(), Corrupt)
      Files.delete(artifact)
      assertEquals(inspect(), Missing)
      Files.writeString(root.resolve("backends/go/lock.json"), "{")
      assertEquals(inspect(), Corrupt)
    }

  test("ordinary and verified lookup reject a pin without a definition digest"):
    withCache { root =>
      val program = unwrap(Parser.parseProgramDef(Path.of(clamp)))
      val block = program.blocks.head
      val cache = storage(root)
      storeClamp(root, program)
      val path = root.resolve("backends/go/lock.json")
      val pin = ujson.read(Files.readString(path))(block.name)
      Files.writeString(path, ujson.Obj(block.name -> pin("ref")).render())
      assertEquals(cache.inspectArtifact(block, program.structs).state, Corrupt)
      assertEquals(cache.inspectVerified(block, program.structs, ProofContext(new Z3Verifier())).state, Corrupt)
      assertEquals(cache.pinned(block.name), None)
    }
