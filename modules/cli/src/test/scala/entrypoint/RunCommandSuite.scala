package entrypoint

import munit.FunSuite

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.concurrent.TimeUnit

class RunCommandSuite extends FunSuite:

  /** Runs the CLI in its own process, since the program under test inherits real file descriptors. */
  private def runCli(script: String, input: String, args: String*): (Int, String, String) =
    val dir = Files.createTempDirectory("formosa-run-")
    val binary = dir.resolve(".formosa/build/go/main")
    Files.createDirectories(binary.getParent)
    Files.writeString(binary, s"#!/bin/sh\n$script\n")
    assert(binary.toFile.setExecutable(true))
    Files.writeString(dir.resolve("main.fz"), "flow Main(n: int) -> value: int\n  value = n\n")

    val out = dir.resolve("out.txt")
    val err = dir.resolve("err.txt")
    val java = Path.of(sys.props("java.home"), "bin", "java").toString
    val command = Seq(java, "-cp", sys.props("java.class.path"), "entrypoint.Main", "run", "main.fz") ++ args
    val process =
      ProcessBuilder(command*).directory(dir.toFile).redirectOutput(out.toFile).redirectError(err.toFile).start()
    val stdin = process.getOutputStream
    stdin.write(input.getBytes(UTF_8))
    stdin.close()
    val finished = process.waitFor(60, TimeUnit.SECONDS)
    if !finished then process.destroyForcibly()
    assert(finished, "formosa run did not finish")
    (process.exitValue(), Files.readString(out), Files.readString(err))

  test("run passes standard input and arguments to the program"):
    val (code, out, _) = runCli("read line; echo \"got $line and $1\"", "hello\n", "7")
    assertEquals(code, 0)
    assert(out.linesIterator.contains("got hello and 7"), out)

  test("run passes standard error through"):
    val (code, _, err) = runCli("echo problem >&2", "")
    assertEquals(code, 0)
    assert(err.linesIterator.contains("problem"), err)

  test("run fails when the program fails"):
    val (code, out, err) = runCli("echo partial; exit 3", "")
    assertEquals(code, 1)
    assert(out.contains("partial"), out)
    assert(err.contains("Program exited with code 3"), err)
