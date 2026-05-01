import entrypoint.CliContext.{BundleStdlibCliContext, CrystallizeCliContext, ParseCliContext, RunFileCliContext, TestCliContext}
import entrypoint.{CLI, CliContext, Core}
import _root_.backend.go.GoBackend
import http.{ChatMessage, CompletionClient, CompletionResult, TokenUsage}
import lang.Result

class CLISuite extends munit.FunSuite:

  private val stubClient = new CompletionClient:
    override def complete(messages: Seq[ChatMessage], temperature: Double): CompletionResult =
      fail("Completion client should not be used in CLI parsing tests")

  private def core: Core =
    Core(
      client = stubClient,
      timeoutSeconds = 10,
      buildArtifacts = false,
      backend = GoBackend
    )

  test("bundle-stdlib command dispatches to the bundle action"):
    var invoked = false

    val cli = new CLI(
      core,
      CliContext(
        runFile = RunFileCliContext((_, _) => fail("run should not be invoked")),
        crystallize = CrystallizeCliContext(_ => fail("crystallize should not be invoked")),
        parse = ParseCliContext(_ => fail("parse should not be invoked")),
        test = TestCliContext(_ => fail("test should not be invoked")),
        bundleStdlib = BundleStdlibCliContext(() => { invoked = true; Right(()) })
      )
    )

    cli.parse(List("bundle-stdlib"))

    assert(invoked)
