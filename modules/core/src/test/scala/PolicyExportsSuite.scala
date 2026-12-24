import lang.*
import lang.backend.*
import lang.parser.Parser
import lang.verification.{GuaranteeReporter, GuaranteeStatus, VerificationResult, Verifier}
import testsupport.TestSupport.*

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.Using

class PolicyExportsSuite extends munit.FunSuite:
  private val program = unwrap(Parser.parseProgramDef(
    """flow helper(x: int) -> value: int
      |  value = x
      |
      |flow onlyInTests(x: int) -> value: int
      |  value = x
      |
      |flow policy(x: int) -> value: int
      |  @ensures result == x
      |  value = helper(x)
      |
      |  test identity
      |    expect policy(7) == onlyInTests(7)
      |""".stripMargin
  ))

  private class Fixture(val formatVersion: Int = 1) extends PolicyExporter:
    val loweringVersion = "fixture-1"
    val trustedInfrastructure = List("test lowering")
    var checks = 0
    var results = List(ExampleResult("policy", "identity", true))
    var path = "src/lib.fixture"

    def render(request: ExportRequest): Result[ExportSources] =
      val code = request.replacement.map(_.content).getOrElse("identity")
      Right(ExportSources(
        List(GeneratedFile(path, code), GeneratedFile("public.api", request.name)),
        List(GeneratedFile("examples.spec", "identity"))
      ))

    def check(request: ExportRequest, staged: Path): Result[List[ExampleResult]] =
      checks += 1
      assert(Files.exists(staged.resolve("examples.spec")))
      Right(results)

  private def target(exporter: PolicyExporter, name: String = "fixture"): LanguageBackend =
    new StubBackend:
      override val id = BackendId(name)
      override def policyExporter = Some(exporter)

  private def temporary(body: Path => Unit): Unit =
    val root = Files.createTempDirectory("formosa-export")
    try body(root)
    finally Using.resource(Files.walk(root))(_.iterator.asScala.toList).reverse.foreach(Files.deleteIfExists(_))

  test("selection separates test helpers and stops at a displaced body"):
    val generated = unwrap(PolicySelection.resolve(program, "policy", None))
    val manual = unwrap(PolicySelection.resolve(program, "policy", Some("policy")))
    assertEquals(generated.release.flows.map(_.name), List("helper", "policy"))
    assertEquals(manual.release.flows.map(_.name), List("policy"))
    assertEquals(manual.withTests.flows.map(_.name), List("onlyInTests", "policy"))
    assertEquals(generated.examples, manual.examples)
    expectFailure(PolicySelection.resolve(program, "policy", Some("onlyInTests")))
    expectFailure(PolicySelection.resolve(program, "policy", Some("helper")))
    expectFailure(PolicySelection.resolve(program, "missing", None))

  test("multi-file export, replacement, inspection and restoration are independent of Go"):
    temporary { root =>
      val fixture = new Fixture()
      val backend = target(fixture)
      val out = root.resolve("out")
      def prepare(b: LanguageBackend) = PolicyExports.prepare(program, b, root, "policy", "rules", None)
      expectFailure(prepare(DummyBackend))
      val bundle = unwrap(prepare(backend))
      unwrap(PolicyExports.publish(bundle, out))
      assert(!Files.exists(out.resolve("examples.spec")))
      val restored = unwrap(PolicyExports.open(program, out, _ => Right(backend)))
      assertEquals(restored.identity, bundle.identity)
      assertEquals(fixture.checks, 1)
      expectFailure(PolicyExports.open(program, out, _ => Right(target(new Fixture(2)))))
      expectFailure(PolicyExports.open(program, out, _ => Right(target(fixture, "another"))))
      val input = Some("policy" -> GeneratedFile("hand.fixture", "handwritten"))
      val manual = unwrap(PolicyExports.prepare(program, backend, root, "policy", "rules", input))
      unwrap(PolicyExports.publish(manual, out))
      val inspected = unwrap(PolicyExports.open(program, out, _ => Right(backend)))
      val solver = new Verifier:
        def verify(condition: lang.verification.VerificationCondition) =
          Right(VerificationResult.Counterexample(Map.empty))
      val report = unwrap(GuaranteeReporter.collect(inspected.selection.release, "policy.fz", solver,
        required = List("policy"), exported = Some(inspected.identity)))
      assertEquals(report.callables.head.status, GuaranteeStatus.Assumed)
      assert(!report.success)
      assertEquals(fixture.checks, 2)
      unwrap(PolicyExports.publish(restored, out))
      assertEquals(Files.readString(out.resolve("src/lib.fixture")), "identity")
    }

  test("unsafe paths, failed or incomplete test results and changed receipts fail closed"):
    temporary { root =>
      val fixture = new Fixture()
      val backend = target(fixture)
      val out = root.resolve("out")
      def prepare = PolicyExports.prepare(program, backend, root, "policy", "rules", None)
      val bundle = unwrap(prepare)
      val passed = fixture.results.head
      val invalid = List(Nil, List(passed, passed), List(passed.copy(passed = false)), List(passed.copy(name = "other")))
      for results <- invalid do
        fixture.results = results
        expectFailure(PolicyExports.publish(bundle, out))
        assert(!Files.exists(out))
      fixture.results = List(passed)
      unwrap(PolicyExports.publish(bundle, out))
      val lock = out.resolve("formosa.lock.json")
      val data = ujson.read(Files.readString(lock))
      data("receipt")("examples")(0)("passed") = false
      Files.writeString(lock, data.render())
      expectFailure(PolicyExports.open(program, out, _ => Right(backend)))
      Files.createSymbolicLink(out.resolve("link"), lock)
      expectFailure(PolicyExports.publish(bundle, out))
      for path <- List("../outside", "_formosa/file", "/absolute", "PUBLIC.api") do
        fixture.path = path
        expectFailure(prepare)
    }
