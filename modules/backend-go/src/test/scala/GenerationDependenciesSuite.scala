package versioning.cas

import backend.go.GoBackend
import lang.*
import lang.model.FormosaType
import lang.parser.Parser
import lang.verification.*
import testsupport.TestSupport.*
import java.nio.file.Files
import scala.jdk.CollectionConverters.*
import scala.util.Using

class GenerationDependenciesSuite extends munit.FunSuite:
  private val source =
    """struct Leaf
      |  value: int
      |struct Tree
      |  entries: [Leaf: 2]
      |struct Extra
      |  label: string
      |block first(input: Tree) -> int
      |  Read ${input.entries[0].value}.
      |""".stripMargin

  test("Go generation includes nested arrays and interpolated types but excludes unreferenced structs"):
    def digest(text: String) =
      val program = unwrap(Parser.parseProgramDef(text))
      val block = program.blocks.head
      val selected = GoBackend.generationStructs(block, program.structs)
      assertEquals(selected.map(_.name), List("Leaf", "Tree"))
      val payload = BlockDigests.signaturePayload(block, program.structs, GoBackend)
      assert(!payload.contains("Extra"))
      BlockDigests.defDigest(block, program.structs, GoBackend)
    assertEquals(digest(source), digest(source.replace("label: string", "label: int")))
    assertNotEquals(digest(source), digest(source.replace("value: int", "value: long")))
    assertNotEquals(digest(source), digest(source.replace("[Leaf: 2]", "[Leaf: 3]")))

  test("retain every inference candidate for literals and fall back on unknown shapes"):
    val p = unwrap(Parser.parseProgramDef("""struct A
        |  n: int
        |struct B
        |  n: string
        |struct C
        |  x: bool
        |block constant() -> int
        |  Return zero.
        |  test with local
        |    local = {n: 1}
        |    expect constant() == 0""".stripMargin))
    val b = p.blocks.head
    assertEquals(GoBackend.generationStructs(b, p.structs).map(_.name), List("A", "B"))
    assertEquals(GoBackend.generationStructs(b, p.structs.tail.tail), p.structs.tail.tail)
    assertEquals(
      GoBackend.generationStructs(b.copy(output = Port("v", FormosaType.Named("Missing"))), p.structs),
      p.structs
    )

  test("proofs depend on the current block and ignore unrelated types and contracts"):
    val root = Files.createTempDirectory("impact-proof")
    try
      val db = CasRepository(root)
      val storage = BlockStorage(db, GoBackend)
      val verifier = new ConfiguredVerifier:
        def configuration = "test"
        def verify(condition: VerificationCondition) = fail("inspection invoked solver")
      val text = """enum State
        |  Idle
        |  Busy
        |struct Other
        |  value: int
        |block copy(x: int) -> int
        |  @ensures result == x
        |  Copy x.
        |flow Main(x: int) -> out: int
        |  @ensures result == x
        |  out = copy(x)""".stripMargin
      val p = unwrap(Parser.parseProgramDef(text))
      val b = p.blocks.head
      val ir = unwrap(BlockImplementation.parse(b, "return x"))
      val block = Block(b, GoBackend.lower(ir).copy(implementation = Some(ir)))
      val ctx = ProofContext(verifier)
      storage.storeBlock(block, p.structs, proofContext = Some(ctx))
      def inspect(src: String) =
        val program = unwrap(Parser.parseProgramDef(src))
        storage.inspectVerified(program.blocks.head, program.structs, ctx).state
      val edits = List(
        text.replace("Busy", "Ready"),
        text.replace("value: int", "value: long"),
        text.replace("result == x\n  out", "result >= x\n  out")
      )
      assertEquals(inspect(text), EvidenceState.Matching)
      edits.foreach(change => assertEquals(inspect(change), EvidenceState.Matching))
      assertEquals(inspect(text.replace("result == x", "result > x")), EvidenceState.Stale)
    finally Using.resource(Files.walk(root))(_.iterator.asScala.toList.reverse.foreach(Files.deleteIfExists(_)))
