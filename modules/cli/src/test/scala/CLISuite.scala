import entrypoint.CliContext.*
import entrypoint.{CLI, CliContext}

class CLISuite extends munit.FunSuite:

  test("bundle-stdlib command dispatches to the bundle action"):
    var invoked = false

    val cli = new CLI(
      CliContext(
        runFile = RunFileCliContext((_, _) => fail("run should not be invoked")),
        crystallize = CrystallizeCliContext((_, _) => fail("crystallize should not be invoked")),
        snapshot = (_, _) => fail("snapshot should not be invoked"),
        impact = _ => fail("impact should not be invoked"),
        report = ReportCliContext(_ => fail("report should not be invoked")),
        exportPolicy = _ => fail("export should not be invoked"),
        verify = VerifyCliContext((_, _, _, _) => fail("verify should not be invoked")),
        parse = ParseCliContext(_ => fail("parse should not be invoked")),
        test = TestCliContext(_ => fail("test should not be invoked")),
        installSkill = InstallSkillCliContext((_, _) => fail("install-skill should not be invoked")),
        bundleStdlib = BundleStdlibCliContext(() => { invoked = true; Right(()) })
      )
    )

    cli.parse(List("bundle-stdlib"))

    assert(invoked)
