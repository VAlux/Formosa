import backend.go.GoBackend
import lang.backend.{GeneratedFile, PolicyExports}
import lang.compiler.GoToolchain
import lang.parser.Parser
import testsupport.TestSupport.*

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.Using

class GoPolicyExporterSuite extends munit.FunSuite:
  private val flight = Path.of("examples/flight-control-system")
  private val program = unwrap(Parser.parseProgramDef(flight.resolve("domain.fz")))
  private val manual = Files.readString(flight.resolve("manual/transition.go"))
  private val consumer = Files.readString(flight.resolve("go-service/consumer_test.go"))

  private def temporary(body: Path => Unit): Unit =
    val root = Files.createTempDirectory("formosa-policy-go")
    try body(root)
    finally Using.resource(Files.walk(root))(_.iterator.asScala.toList).reverse.foreach(Files.deleteIfExists(_))

  private def prepare(base: Path, text: String, name: String = "policy") =
    PolicyExports.prepare(program, GoBackend, "canTransition", name,
      Some("canTransition" -> GeneratedFile("manual.go", text)))

  test("Go rejects invalid bindings before publishing a package"):
    temporary { base =>
      val out = base.resolve("policy")
      expectFailure(prepare(base, manual, "main"))
      expectFailure(prepare(base, manual, "invalid-name"))
      expectFailure(prepare(base, "//go:build linux\n" + manual))
      for text <- List(
        manual.replace("package policy", "package wrong"),
        "package policy\nfunc canTransition(a, b int32) bool { return false }",
        "package policy\nfunc other(a, b FlightStatus) bool { return false }"
      ) do
        expectFailure(PolicyExports.publish(unwrap(prepare(base, text)), out))
        assert(!Files.exists(out))
    }

  test("names that collide in Go are rejected or made private before compilation"):
    temporary { base =>
      def select(text: String, root: String) =
        val p = unwrap(Parser.parseProgramDef(text.stripMargin))
        PolicyExports.prepare(p, GoBackend, root, "policy", None)
      val conflict = expectFailure(select(
        """enum RiskLevel
          |  Low
          |  High
          |
          |flow riskLevel(level: RiskLevel) -> same: RiskLevel
          |  @ensures result == level
          |  same = level
          |""", "riskLevel"))
      assert(render(conflict).contains("Go export: Conflicting public Go names: RiskLevel"), render(conflict))
      for name <- List("errors", "fmt", "init", "Main2") do
        val bundle = unwrap(select(
          s"""enum Kind
             |  Low
             |  High
             |
             |flow $name(kind: Kind) -> same: Kind
             |  @ensures result == kind
             |  same = kind
             |
             |  test low
             |    expect $name(Kind.Low) == Kind.Low
             |""", name))
        unwrap(PolicyExports.publish(bundle, base.resolve(name)))
    }

  test("an exported flow and its examples can sort"):
    temporary { base =>
      def files(body: String, check: String) =
        val p = unwrap(Parser.parseProgramDef(
          s"""flow largest(n: int) -> out: int
             |  out = list<int>[1, n, 2].sortBy(x => -x)[0]
             |
             |flow cmp(n: int) -> best: int
             |  @ensures result <= n
             |  best = $body
             |
             |  test case
             |    $check
             |""".stripMargin))
        val out = base.resolve(s"p${body.length}")
        unwrap(PolicyExports.publish(unwrap(PolicyExports.prepare(p, GoBackend, "cmp", "policy", None)), out))
        Using.resource(Files.walk(out))(_.iterator.asScala.map(_.getFileName.toString).toSet)
      assert(files("list<int>[n, 2].sortBy(x => x)[0]", "expect cmp(5) == 2")("sort.go"))
      val helper = files("n", "expect cmp(largest(3)) == 3")
      assert(!helper("sort.go"), helper.toString)
    }

  test("a missing Go toolchain is reported without publishing"):
    temporary { base =>
      Files.writeString(base.resolve("policy.go"), "package policy")
      val result = GoToolchain.testPackage(base, goPath = base.resolve("missing").toString)
      assertEquals(result.exitCode, 127)
      assert(result.stderr.contains("Could not run"), result.stderr)
    }

  test("the independent matrix detects a wrong decision outside the inline examples"):
    temporary { base =>
      val out = base.resolve("policy")
      val extra = manual.replace("case FlightStatusDelayed:",
        "case FlightStatusDelayed:\n if to == FlightStatusInAir { return true }")
      unwrap(PolicyExports.publish(unwrap(prepare(base, extra)), out))
      val matrix = GoToolchain.testPackage(out, Some(consumer))
      assert(!matrix.success)
      val messages = matrix.stdout.linesIterator.flatMap(line => ujson.read(line).obj.get("Output").map(_.str))
      assert(messages.exists(_.contains("1 -> 3")), matrix.stdout)
    }

  test("public enum types are distinct and helpers used only by examples are omitted"):
    temporary { base =>
      val out = base.resolve("rules")
      val p = unwrap(Parser.parseProgramDef(
        """enum First
          |  A
          |  B
          |
          |enum Second
          |  A
          |  B
          |
          |flow helper(x: First) -> resultValue: First
          |  resultValue = x
          |
          |flow Pick(x: First, y: Second) -> chosen: First
          |  @ensures result == x
          |  chosen = x
          |
          |  test select first
          |    expect Pick(helper(First.A), Second.A) == First.A
          |""".stripMargin))
      val bundle = unwrap(PolicyExports.prepare(p, GoBackend, "Pick", "policy", None))
      unwrap(PolicyExports.publish(bundle, out))
      val source = Using.resource(Files.list(out)) { files =>
        files.iterator.asScala.filter(_.toString.endsWith(".go")).map(Files.readString(_)).mkString
      }
      assert(!source.contains("func helper("))
      val invalid = """package consumer
                      |import "formosa_generated/policy"
                      |var _, _ = policy.Pick(policy.SecondA, policy.FirstA)
                      |""".stripMargin
      val check = GoToolchain.testPackage(out, Some(invalid))
      assert(!check.success)
      assert((check.stdout + check.stderr).contains("cannot use"), check.stdout + check.stderr)
    }
