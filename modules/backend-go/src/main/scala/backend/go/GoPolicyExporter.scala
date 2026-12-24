package backend.go

import backend.go.FormosaGoTypeMapping.*
import backend.go.source.GoSourceTemplateEngine.renderGoFile
import lang.*
import lang.backend.*
import lang.compiler.{GoToolchain, StructuredFlowGoGenerator, TestHarnessGenerator}
import lang.model.FormosaType
import lang.model.flow.Flow

import java.nio.file.Path
import scala.util.control.NonFatal

object GoPolicyExporter extends PolicyExporter:
  val formatVersion = 1
  val loweringVersion = "go-policy-v1"
  val trustedInfrastructure = List("Go lowering", "Go compiler", "Go runtime")

  // Imports in the wrapper and examples share the package scope with private functions.
  private val reserved = Set("_", "init", "errors", "fmt", "testing")

  private def internal(name: String): String =
    val id = sanitizeName(name)
    if id.head.isUpper || reserved(id) then s"formosa_$id" else id

  private def publicName(name: String): String =
    val id = sanitizeTypeName(name)
    if id.head.isUpper then id else s"Formosa$id"

  private def publicType(tpe: FormosaType): String = tpe match
    case d: FormosaType.Finite => publicName(d.id)
    case other => mapType(other)

  private def domainSource(domain: FormosaType.Finite): String =
    val name = publicType(domain)
    val variants = domain.variants.zipWithIndex.map { (v, n) =>
      val public = name + fieldName(v)
      s"  $public $name = $n\n  ${variantName(domain, v)} = $public"
    }
    s"type $name int32\ntype ${enumName(domain)} = $name\nconst (\n${variants.mkString("\n")}\n)"

  private def wrapper(root: Flow, pkg: String): String =
    val result = publicType(root.output.tpe)
    val args = root.inputs.indices.map(i => s"a$i")
    val params = args.zip(root.inputs).map((a, p) => s"$a ${publicType(p.tpe)}").mkString(", ")
    def guard(id: String, port: Port): List[String] = port.tpe match
      case d: FormosaType.Finite =>
        val message = quoteGoString(s"invalid ${d.id} value for ${port.name}")
        List(s"if $id < 0 || $id >= ${d.variants.size} { var zero $result; return zero, errors.New($message) }")
      case _ => Nil
    val inputs = args.zip(root.inputs).flatMap(guard)
    val output = guard("value", root.output)
    val call = s"value := ${internal(root.name)}(${args.mkString(", ")})"
    val body = inputs ++ List(call) ++ output ++ List("return value, nil")
    val signature = s"func ${publicName(root.name)}($params) ($result, error)"
    renderGoFile(Option.when(inputs.nonEmpty || output.nonEmpty)("errors").toList,
      s"$signature {\n  ${body.mkString("\n  ")}\n}", pkg)

  private def validateSource(text: String): Unit =
    require(!text.linesIterator.exists { line =>
      val s = line.trim
      s.startsWith("//go:") || s.startsWith("// +build")
    }, "Go build constraints and directives are unsupported in policy implementations")

  private def pinned(file: GeneratedFile, pkg: String): String =
    validateSource(file.content)
    val clause = "(?m)^package[ \\t]+main[ \\t]*$".r
    require(clause.findFirstIn(file.content).nonEmpty, "Expected a package main Go artifact")
    clause.replaceFirstIn(file.content, s"package $pkg")

  def render(request: ExportRequest): Result[ExportSources] =
    try
      val pkg = request.name
      require(pkg.matches("[A-Za-z_][A-Za-z0-9_]*") && pkg != "_" && pkg != "main" && sanitizeName(pkg) == pkg,
        s"Invalid Go package name '$pkg'")
      val selection = request.selection
      val p = selection.withTests
      val root = selection.release.flows.find(_.name == selection.root).get
      val blocks = p.blocks.map(b => b.name -> b).toMap
      val flows = p.orderedFlows.map(f => f.name -> f).toMap
      val deployed = (selection.release.blocks.map(_.name) ++ selection.release.flows.map(_.name)).toSet
      val names = (blocks.keySet ++ flows.keySet).toList.sortBy(n => (!deployed(n), n))
      require(names.map(internal).distinct.size == names.size, "Conflicting Go callable names")
      val public = publicName(root.name) :: p.enums.flatMap { d =>
        publicType(d) +: d.variants.map(v => publicType(d) + fieldName(v))
      }
      val conflicts = public.diff(public.distinct).distinct.sorted
      require(conflicts.isEmpty,
        s"Conflicting public Go names: ${conflicts.mkString(", ")}. Rename the flow, enum or variant")
      val release = List.newBuilder[GeneratedFile]
      val tests = List.newBuilder[GeneratedFile]
      release += GeneratedFile("policy.go", wrapper(root, pkg))
      p.enums.sortBy(d => (!selection.release.enums.contains(d), d.id)).zipWithIndex.foreach { (domain, i) =>
        val public = selection.release.enums.contains(domain)
        val suffix = if public then ".go" else "_test.go"
        val source = renderGoFile(Nil, domainSource(domain), pkg)
        (if public then release else tests) += GeneratedFile(s"domain_$i$suffix", source)
      }
      names.zipWithIndex.foreach { (name, index) =>
        val code = if selection.replaced.contains(name) then
          val file = request.replacement.getOrElse(sys.error("Missing replacement source"))
          require(file.path.endsWith(".go") && !file.path.endsWith("_test.go"), "Expected a Go source file")
          validateSource(file.content)
          val (in, out) = flows.get(name) match
            case Some(flow) => (flow.inputs, flow.output)
            case None => (blocks(name).inputs, blocks(name).output)
          val params = in.map(p => publicType(p.tpe)).mkString(", ")
          val binding = s"var _ func($params) ${publicType(out.tpe)} = ${internal(name)}"
          release += GeneratedFile("binding.go", renderGoFile(Nil, binding, pkg))
          List(file.content)
        else flows.get(name) match
          case Some(flow) =>
            List(StructuredFlowGoGenerator.renderFlow(flow, blocks, Map.empty, flows, Nil,
              packageName = pkg, callableName = internal))
          case None =>
            require(sanitizeName(name) == internal(name), s"Pinned Go block '$name' needs a private function name")
            request.pins(name).files.map(pinned(_, pkg))
        code.zipWithIndex.foreach { (src, i) =>
          val suffix = if deployed(name) then ".go" else "_test.go"
          val file = GeneratedFile(s"impl_${index}_$i$suffix", src)
          (if deployed(name) then release else tests) += file
        }
      }
      if selection.examples.nonEmpty then
        val harness = TestHarnessGenerator.renderPackageTests(pkg, selection.examples, blocks, flows, internal)
        tests += GeneratedFile("examples_test.go", harness)
      Right(ExportSources(release.result(), tests.result()))
    catch case NonFatal(e) => Result.failure(DiagnosticDomain.compiling, s"Go export: ${PolicyExports.reason(e)}")

  def check(request: ExportRequest, staged: Path): Result[List[ExampleResult]] =
    val run = GoToolchain.testPackage(staged)
    val events = run.stdout.linesIterator.flatMap(line => scala.util.Try(ujson.read(line)).toOption).toList
    if !run.success then
      val details = events.flatMap(_.obj.get("Output").map(_.str)).mkString
      Result.failure(DiagnosticDomain.testing, s"Go policy validation failed\n${run.stderr}\n$details")
    else
      val passed = events.filter(e => e("Action").str == "pass").flatMap(_.obj.get("Test").map(_.str))
      Right(request.selection.examples.zipWithIndex.map { case ((owner, test), index) =>
        ExampleResult(owner, test.name, passed.count(_ == s"TestFormosa$index") == 1)
      })
