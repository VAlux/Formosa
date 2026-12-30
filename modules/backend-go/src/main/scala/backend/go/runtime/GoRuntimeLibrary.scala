package runtime

import lang.model.BuiltinDef
import _root_.backend.go.source.GoSourceTemplateEngine
import _root_.backend.go.source.ResourceLoader

object GoRuntimeLibrary:
  def render(requiredBuiltins: Iterable[BuiltinDef]): Option[String] =
    val families = requiredBuiltins.map(_.runtimeFamily).toSet
    if families.isEmpty then None
    else
      val imports = families.flatMap(importsFor).toList
      // Kept apart because it needs a struct that only programs importing the module declare.
      val size = if requiredBuiltins.exists(_.name == "terminalSize") then List(source("terminal_size.go")) else Nil
      val body = (families.toList.sorted.flatMap(sourceFor).distinct ++ size).mkString("\n\n")
      Some(GoSourceTemplateEngine.renderGoFile(imports, body))

  /** Reports runtime failures without a Go trace. Every program and flow test needs this file. */
  val failures: String = GoSourceTemplateEngine.renderGoFile(Set("fmt", "os"), source("failure.go"))

  /** Orders the items of a list for `sortBy`. Only programs and libraries that use it get this file. */
  def sorting(packageName: String = "main"): String =
    GoSourceTemplateEngine.renderGoFile(Nil, source("sort.go"), packageName)

  private def importsFor(family: String): Set[String] = family match
    case "foundation" => Set("strings", "strconv", "unicode/utf8")
    case "env"      => Set("os")
    case "fs"       => Set("io", "os", "unicode/utf8")
    case "http"     => Set("bufio", "fmt", "io", "net", "net/http", "strings", "sync")
    case "log"      => Set("log")
    case "process"  => Set("bytes", "os", "os/exec")
    case "random"   => Set("crypto/rand", "math/big", "time")
    case "strings"  => Set("unicode/utf8")
    case "terminal" => Set("bufio", "fmt", "os", "os/exec", "os/signal", "strings", "sync/atomic", "syscall", "time")
    case "time"     => Set("time")
    case _           => Set.empty

  private def sourceFor(family: String): List[String] = family match
    case "foundation" => List(source("foundation.go"))
    case "env"      => List(source("env.go"))
    case "fs"       => List(source("error_code.go"), source("fs.go"))
    case "http"     => List(source("http.go"))
    case "log"      => List(source("log.go"))
    case "process"  => List(source("error_code.go"), source("process.go"))
    case "random"   => List(source("random.go"))
    case "strings"  => List(source("strings.go"))
    case "terminal" => List(source("terminal.go"))
    case "time"     => List(source("time.go"))
    case _           => Nil

  private def source(name: String): String =
    ResourceLoader.load(s"runtime/$name")
