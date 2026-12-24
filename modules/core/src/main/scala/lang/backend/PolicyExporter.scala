package lang.backend

import lang.*
import lang.model.{BlockKind, FormosaType}
import lang.model.flow.OrderedFlow
import lang.parser.Parser

import java.nio.file.Path
import scala.collection.mutable
import scala.util.boundary
import scala.util.boundary.break

/** Rendering must be deterministic and tool-free. Only check may execute the selected code. */
trait PolicyExporter:
  def formatVersion: Int
  def loweringVersion: String
  def trustedInfrastructure: List[String]
  def render(request: ExportRequest): Result[ExportSources]
  def check(request: ExportRequest, staged: Path): Result[List[ExampleResult]]

final case class ExampleResult(owner: String, name: String, passed: Boolean)
final case class ExportSources(release: List[GeneratedFile], tests: List[GeneratedFile])
final case class ExportRequest(
    name: String,
    selection: PolicySelection,
    pins: Map[String, GeneratedArtifact],
    replacement: Option[GeneratedFile]
)

/** The executable inventory and the larger inventory needed to run its examples. */
final case class PolicySelection(
    root: String,
    release: ProgramDef,
    withTests: ProgramDef,
    replaced: Option[String]
):
  val examples: List[(String, CallableTest)] =
    (release.flows.flatMap(f => f.tests.map(f.name -> _)) ++
      release.blocks.flatMap(b => b.tests.map(b.name -> _))).sortBy((owner, t) => (owner, t.name))

object PolicySelection:
  def resolve(program: ProgramDef, root: String, replaced: Option[String]): Result[PolicySelection] = boundary:
    def invalid(message: String): Nothing = break(Result.failure(DiagnosticDomain.compiling, message))
    val flows = program.flows.map(f => f.name -> f).toMap
    val ordered = program.orderedFlows.map { f =>
      f.name -> (if replaced.contains(f.name) then f.copy(statements = Nil) else f)
    }.toMap
    val blocks = program.blocks.map(b => b.name -> b).toMap
    val target = flows.getOrElse(root, invalid(s"Unknown policy flow '$root'"))
    if target.contract.ensures.isEmpty then invalid(s"Exported flow '$root' must declare @ensures")
    if target.contract.requires.nonEmpty then invalid(s"Exported flow '$root' cannot require unchecked preconditions")
    val seen = mutable.Set.empty[String]

    def visit(seeds: List[List[String]]): Unit =
      val queue = mutable.Queue.from(seeds)
      while queue.nonEmpty do
        val path = queue.dequeue()
        val name = path.last
        def reject(reason: String): Nothing = invalid(s"Cannot export ${path.mkString(" -> ")}: $reason")
        if seen.add(name) then
          if name.equalsIgnoreCase("Main") then reject("Main is an executable entrypoint")
          val (ports, contract) = (flows.get(name), blocks.get(name)) match
            case (Some(f), None) =>
              if f.effectiveEffects.nonEmpty then reject("effectful flow")
              OrderedFlow.getCalleeNames(ordered(name)).toList.sorted.foreach(c => queue.enqueue(path :+ c))
              (f.output :: f.inputs, f.contract)
            case (None, Some(b)) if b.kind == BlockKind.Function && !b.isEffect && b.effectiveEffects.isEmpty =>
              (b.output :: b.inputs, b.contract)
            case _ => reject("expected a pure flow or function block")
          if replaced.contains(name) && contract.ensures.isEmpty then reject("replacement requires @ensures")
          ports.foreach { port =>
            port.tpe match
              case FormosaType.Bool | FormosaType.Int32 | FormosaType.Int64 | _: FormosaType.Finite => ()
              case t => reject(s"unsupported port '${port.name}' of type ${t.render}")
          }

    def subset(includeExamples: Boolean): ProgramDef =
      val selectedFlows = program.flows.filter(f => seen(f.name))
      val selectedBlocks = program.blocks.filter(b => seen(b.name))
      val selectedOrdered = selectedFlows.map(f => ordered(f.name))
      val domains = mutable.Set.empty[String]
      TypeDependencies.visit((selectedOrdered, selectedFlows.map(_.contract), selectedBlocks.map(_.contract))) {
        case t: FormosaType.Finite => domains += t.id
      }
      if includeExamples then
        TypeDependencies.visit((selectedFlows.map(_.tests), selectedBlocks.map(_.tests))) {
          case t: FormosaType.Finite => domains += t.id
        }
      ProgramDef(
        blocks = selectedBlocks, flows = selectedFlows, orderedFlows = selectedOrdered,
        sources = program.sources, enums = program.enums.filter(e => domains(e.id))
      )

    visit(List(List(root)))
    replaced.filterNot(seen).foreach(n => invalid(s"Replacement '$n' is unreachable from '$root'"))
    val release = subset(false)
    val tests = release.flows.map(f => f.name -> f.tests) ++ release.blocks.map(b => b.name -> b.tests)
    visit(tests.flatMap { (owner, cases) =>
      cases.flatMap(t => Parser.collectTestCallees(t).toList.sorted.map(c => List(owner, t.name, c)))
    })
    Right(PolicySelection(root, release, subset(true), replaced))
