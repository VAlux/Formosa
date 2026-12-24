package entrypoint

import backend.go.GoBackend
import http.{ChatMessage, CompletionClient, CompletionResult, TokenUsage}
import lang.{BlockDef, ProgramDef}
import lang.compiler.{Crystalliser, LLMCompiler}
import lang.parser.Parser
import lang.verification.*
import testsupport.TestSupport.*
import verification.smt.Z3Verifier
import versioning.cas.{BlockDigests, ProofContext}

import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.file.{Files, Path}
import scala.concurrent.{Await, ExecutionContext}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

class VerifiedGenerationSuite extends munit.FunSuite:
  given ExecutionContext = ExecutionContext.global

  private class Responses(replies: String*) extends CompletionClient:
    val requests = collection.mutable.ArrayBuffer.empty[Seq[ChatMessage]]
    def complete(messages: Seq[ChatMessage], temperature: Double): CompletionResult =
      requests += messages
      require(requests.size <= replies.size, "Unexpected model call")
      CompletionResult(replies(requests.size - 1), TokenUsage.Zero, "fake", "ir")

  private def solver(): Z3Verifier =
    assume(
      sys.env.contains("FORMOSA_Z3_PATH") ||
        sys.env
          .getOrElse("PATH", "")
          .split(java.io.File.pathSeparator)
          .exists(d => Files.isExecutable(Path.of(d, "z3"))),
      "Install Z3 to run verified generation tests"
    )
    new Z3Verifier()

  private def withWorkspace(body: Path => Unit): Unit =
    val root = Files.createTempDirectory("verified-generation-")
    try body(root)
    finally
      val files = Using.resource(Files.walk(root))(_.iterator.asScala.toList)
      files.reverse.foreach(Files.deleteIfExists(_))

  private def compile(block: BlockDef, client: CompletionClient, verifier: Verifier) =
    Await.result(new LLMCompiler(client, verifier = Some(verifier)).generate(block), 30.seconds)

  private val spec =
    """block floorZero(x: int) -> int
      |  @requires x >= -100
      |  @ensures result >= 0
      |  Return x with a minimum of zero.
      |  test positive
      |    expect floorZero(4) == 4
      |  test negative
      |    expect floorZero(-3) == 0
      |
      |flow adjust(x: int) -> y: int
      |  @requires x >= -100
      |  @ensures result >= 0
      |  y = floorZero(x)
      |
      |flow Main(x: int) -> y: int
      |  @requires x >= -100
      |  @ensures result >= 0
      |  y = adjust(x)""".stripMargin

  private val correct = "let low: bool = x < 0\nreturn if low then 0 else x"
  private def parse(text: String) = unwrap(Parser.parseProgramDef(text))

  test("retries IR, counterexample and harness failures, links proven Go and reuses only matching evidence"):
    withWorkspace { root =>
      val engine = solver()
      val program = parse(spec)
      val block = program.blocks.head
      val client = new Responses("return call(x)", "return x", "return 0", correct)
      val core = Core(client, 60, false, GoBackend, Some(engine), root)
      val storage = core.blockStorage
      // An ordinary artifact must never bypass the verified generator.
      storage.storeBlock(ReportFixtures.fixture(block, "unverified"))
      val report = unwrap(Crystalliser.crystallize(core)(program))
      assertEquals(report.blocks.head.attempts, 4)
      val prompts = client.requests.map(_.last.content)
      assert(prompts.head.contains("@requires x >= -100") && prompts.head.contains("@ensures result >= 0"))
      assert(prompts.head.contains("minimum of zero") && prompts.head.contains("floorZero(4)"))
      assert(prompts(1).contains("Invalid IR"))
      assert(prompts(2).contains("Counterexample") && prompts(2).contains("result = -"), prompts(2))
      assert(prompts(3).contains("FAIL floorZero :: positive"), prompts(3))
      assert(Files.isExecutable(root.resolve("build/go/main")))
      val again = unwrap(Crystalliser.crystallize(core)(program))
      assertEquals(again.cachedCount, 1)
      assertEquals(client.requests.size, 4)

      def cached(p: ProgramDef, verifier: ConfiguredVerifier = engine) =
        storage.tryLoadVerified(p.blocks.head, p.structs, new ProofContext(verifier))
      def verify(p: ProgramDef) =
        unwrap(ProgramVerifier.verify(p, engine, Some("Main"), _ => cached(p).flatMap(_.artifact.implementation)))
      val proof = verify(program)
      assertEquals(proof.assumedBlocks, Nil)
      assertEquals(proof.verifiedBlocks, List("floorZero"))
      assertEquals(proof.flows.map(_.name), List("adjust", "Main"))
      val file = Files.writeString(root.resolve("floor.fz"), spec)
      val output = new ByteArrayOutputStream
      val exit = Console.withOut(new PrintStream(output)) {
        Main.run(Array("verify", file.toString), () => fail("No provider settings needed"), root)
      }
      val text = output.toString("UTF-8")
      assertEquals(exit, Main.ExitCode.SUCCESS)
      assert(text.contains("Reverified block IR: floorZero.") && text.contains("0 block assumptions"), text)
      val changed = parse(spec.replaceFirst("result >= 0", "result >= 1"))
      assertEquals(
        BlockDigests.defDigest(block, Nil, GoBackend),
        BlockDigests.defDigest(changed.blocks.head, Nil, GoBackend)
      )
      assertEquals(verify(changed).assumedBlocks, List("floorZero"))
      assert(cached(parse(spec.replace("result >= 0", " ( result  >=  0 )"))).nonEmpty)
      assert(cached(parse(spec.replace("minimum of zero", "minimum of 0"))).isEmpty)
      assert(cached(parse(spec.replace("4) == 4", "4) == 5"))).isEmpty)
      assert(cached(parse(spec.replace("y = adjust", "@ensures result < 100\n  y = adjust"))).nonEmpty)
      assert(cached(program, new Z3Verifier(11)).isEmpty)
      val loaded = cached(program).get
      val ir = loaded.artifact.implementation.get
      assertEquals(GoBackend.lower(ir), loaded.artifact.copy(implementation = None))
      val pin = ujson.read(Files.readString(root.resolve("backends/go/lock.json")))(block.name)
      val digest = pin("ref").str.stripPrefix("sha256:")
      val dir = root.resolve(s"backends/go/sha256/${digest.take(2)}/${digest.slice(2, 4)}/$digest")
      val source = dir.resolve("files/floorZero.go")
      Files.writeString(source, "modified")
      assert(cached(program).isEmpty)
      Files.writeString(source, loaded.source)
      val record = dir.resolve(s"proofs/${pin("proof").str}.json")
      val original = Files.readString(record)
      assert(original.contains("proven") && original.contains("scalar-bv"))
      Files.writeString(record, original.replace("scalar-bv-v1", "scalar-bv-v0"))
      assertEquals(verify(program).assumedBlocks, List("floorZero"))
      Files.writeString(record, original.replace("then 0", "then 1"))
      assert(cached(program).isEmpty)
      Files.writeString(record, original)
      assert(cached(program).nonEmpty)
      storage.storeBlock(loaded.copy(artifact = GoBackend.lower(ir)))
      assert(cached(program).isEmpty)
    }

  test("signed constants wrap at runtime at both widths, with hygienic locals and boolean operations"):
    val engine = solver()
    for (sort, max, min) <- List(
        ("int", "2147483647", "-2147483648"),
        ("long", "9223372036854775807", "-9223372036854775808")
      )
    do
      val block = parse(s"""block wrap(flag: bool) -> $sort
                           |  @ensures flag implies result == $min
                           |  @ensures not flag implies result == $max
                           |  Select wrapped or maximum.
                           |  test wrapped
                           |    expect wrap(true) == $min
                           |  test maximum
                           |    expect wrap(false) == $max""".stripMargin).blocks.head
      val text = s"""let var: $sort = $max + 1
                    |let v0: bool = (flag implies false) or not (true and flag)
                    |return if v0 then var - 1 else -var * 1""".stripMargin
      val artifact = unwrap(compile(block, new Responses(text), engine))
      assertEquals(
        GoBackend.lower(unwrap(BlockImplementation.parse(block, text))).primaryContent,
        artifact.primaryContent
      )

  test("inconclusive proofs, unsatisfiable assumptions and exhausted retries cannot produce an artifact"):
    val unknown = new Verifier:
      def verify(condition: VerificationCondition) = Right(VerificationResult.Unknown("timeout"))
    val block = parse(spec).blocks.head
    val client = new Responses(correct)
    assert(render(expectFailure(compile(block, client, unknown))).contains("Inconclusive"))
    assertEquals(client.requests.size, 1)
    val engine = solver()
    val impossible = parse(spec.replaceFirst("x >= -100", "x < x")).blocks.head
    assert(render(expectFailure(compile(impossible, new Responses(correct), engine))).contains("Unsatisfiable"))
    val bad = new Responses(List.fill(10)("return x")*)
    val message = render(expectFailure(compile(block, bad, engine)))
    assert(message.contains("Counterexample") && message.contains("10 attempts"), message)
    assertEquals(bad.requests.size, 10)

  test("verified builds keep ordinary generation for uncontracted blocks and skip unreachable blocks"):
    withWorkspace { root =>
      val program = parse("""block flip(value: bool) -> bool
          |  @ensures result == (not value)
          |  Invert the flag.
          |block plain(value: bool) -> bool
          |  Pass the flag through.
          |block unreachable(x: int) -> int
          |  @ensures result == 1
          |  Return one.
          |flow Main(value: bool) -> answer: bool
          |  answer = plain(flip(value))""".stripMargin)
      val client = new Responses("return not value", "func plain(value bool) bool { return value }")
      val core = Core(client, 60, false, GoBackend, Some(solver()), root)
      val result = unwrap(Crystalliser.crystallize(core)(program))
      assertEquals(result.generatedCount, 2)
      assert(client.requests.head.head.content.contains("scalar implementation IR"))
      assert(client.requests.last.head.content.contains("single Go function"))
      assertEquals(core.blockStorage.pinned("unreachable"), None)
      val pins = ujson.read(Files.readString(root.resolve("backends/go/lock.json")))
      assert(pins("flip").obj.contains("proof"))
      assert(!pins("plain").obj.contains("proof"))
    }

  test("replays candidate proofs before clearing assumptions and rejects mismatched definitions"):
    val engine = solver()
    val program = parse(spec)
    val block = program.blocks.head
    val wrong = unwrap(BlockImplementation.parse(block, "return x"))
    val failure = expectFailure(ProgramVerifier.verify(program, engine, evidence = _ => Some(wrong)))
    assert(render(failure).contains("Counterexample"))
    val other = unwrap(BlockImplementation.parse(block.copy(description = "Different"), correct))
    val result = unwrap(ProgramVerifier.verify(program, engine, evidence = _ => Some(other)))
    assertEquals(result.assumedBlocks, List(block.name))
    assertEquals(result.verifiedBlocks, Nil)

  test("requires-only blocks fail without model calls or cache writes"):
    withWorkspace { root =>
      val program = parse(spec.replaceFirst("  @ensures result >= 0\n", ""))
      val client = new Responses()
      val core = Core(client, 60, false, GoBackend, Some(new Z3Verifier()), root)
      val failure = expectFailure(Crystalliser.crystallize(core)(program))
      assert(render(failure).contains("missing @ensures"))
      assert(client.requests.isEmpty)
      assertEquals(core.blockStorage.pinned("floorZero"), None)
    }

  test("the documented clamp implementation meets all five guarantees and both examples"):
    val engine = solver()
    val program = unwrap(Parser.parseProgramDef(Path.of("examples/verified-clamp.fz").toAbsolutePath))
    val text = "let bounded: int = if x < low then low else x\nreturn if bounded > high then high else bounded"
    val artifact = unwrap(compile(program.blocks.head, new Responses(text), engine))
    val report = unwrap(ProgramVerifier.verify(program, engine, evidence = _ => artifact.implementation))
    assertEquals(report.assumedBlocks, Nil)
    assertEquals(report.verifiedBlocks, List("clamp"))
