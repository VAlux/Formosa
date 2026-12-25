package lang.impact

import lang.*
import lang.backend.LanguageBackend
import lang.model.{AssetReferences, BlockKind, FormosaType}
import lang.model.flow.{FlowExpr, FlowLiteral, OrderedFlow}
import lang.parser.{Parser, RawProgramDef}
import lang.verification.{ConfiguredVerifier, Contract}
import versioning.cas.{BlockDigests, BlockStorage}
import java.nio.file.Path
import versioning.Fingerprint.hash

final case class ProgramDependencies(snapshot: ProgramSnapshot, program: Result[ProgramDef])

object ProgramDependencies:
  private def call(name: String) = "call:" + name
  private def typ(name: String) = "type:" + name
  private def const(name: String) = "const:" + name
  private def testId(owner: String, name: String) = s"test:$owner / $name"
  private def types(ports: List[Port]) = ports.flatMap(p => TypeDependencies.names(p.tpe)).map(typ)
  private def edges(values: (String, Iterable[String])*) =
    values.collect { case (key, ids) if ids.nonEmpty => key -> ids.toList.distinct.sorted }.toMap

  private def contractParts(c: Contract): Map[String, String] =
    if c.clauses.isEmpty then Map.empty
    else
      def clauses(xs: List[lang.verification.ContractClause]) =
        xs.map(x => (x.predicate.canonical, x.proof.map(_.name))).distinct.sortBy(_.toString)
      Map(
        "contract" -> hash(
          List(clauses(c.requires), clauses(c.ensures), clauses(c.invariants), clauses(c.decreases.toList))
        )
      )

  private def coverage(body: Any): List[List[String]] =
    val result = List.newBuilder[List[String]]
    TypeDependencies.visit(body) { case FlowExpr.Match(_, arms, None, _) =>
      val variants = arms.collect { case MatchArm(FlowLiteral.Variant(d, name), _) => s"${d.id}.$name" }
      if variants.nonEmpty then result += variants
    }
    result.result()

  def read(
      file: Path,
      root: Path,
      backend: LanguageBackend,
      storage: BlockStorage,
      verifier: ConfiguredVerifier
  ): Result[ProgramDependencies] =
    ImportResolver.mergedSource(ImportSource.fromFile(file)).map { raw =>
      val program = Parser.buildProgramDef(raw)
      val entry = ProgramSnapshot.relative(file, root)
      def location(s: Option[SourceRef]) = s.map { ref =>
        val path = if ref.path.startsWith("std/") then ref.path else ProgramSnapshot.relative(Path.of(ref.path), root)
        SourceRef(path, ref.line)
      }
      val surface = rawNodes(raw).map(d => d.copy(source = location(d.source)))
      val rawHashes = surface.map(d => d.id -> d.parts("source")).toMap
      val nodes = program match
        case Left(_) => surface
        case Right(p) =>
          new GraphBuilder(p, backend, storage, verifier).build().map(d => d.copy(source = location(d.source)))
      ProgramDependencies(ProgramSnapshot(entry, backend.id.value, nodes.sortBy(_.id), rawHashes), program)
    }

  private final class GraphBuilder(
      p: ProgramDef,
      backend: LanguageBackend,
      storage: BlockStorage,
      verifier: ConfiguredVerifier
  ):
    private val sources = p.sources
    private val trace = ProgramTrace.from(p).toOption
    private val active = trace.toList.flatMap { t =>
      t.blocks.keys ++ t.builtins.keys ++ t.flows.keys ++
        p.orderedFlows
          .filter(f => f.name.equalsIgnoreCase("Main") || t.flows.contains(f.name))
          .flatMap(f => OrderedFlow.getCalleeNames(f) + f.name)
    }.toSet
    private val all = List.newBuilder[Declaration]

    private def add(d: Declaration): Unit =
      all += d.copy(reachable = d.id.startsWith("call:") && active(d.name))

    private def tests(owner: String, cases: List[CallableTest]): Unit =
      cases.foreach { test =>
        add(
          Declaration(
            testId(owner, test.name),
            "test",
            sources.tests.get(owner -> test.name),
            Map("test" -> hash(test.statements)),
            edges(
              "owner" -> List(call(owner)),
              "calls" -> Parser.collectTestCallees(test).map(call),
              "types" -> TypeDependencies.literals(test, p.structs).map(typ)
            )
          )
        )
      }

    private def constants(): Unit =
      p.constants.foreach(c => add(Declaration(const(c.name), "const", Some(c.source), Map("value" -> hash(c.value)))))

    private def typesAndFields(): Unit =
      p.enums.foreach { e =>
        add(
          Declaration(
            typ(e.id),
            "enum",
            sources.enums.get(e.id),
            Map("variants" -> hash(e.variants)),
            variants = e.variants.toList
          )
        )
      }
      p.structs.foreach { s =>
        add(
          Declaration(
            typ(s.name),
            "struct",
            sources.structs.get(s.name),
            Map("fields" -> hash(s.fields)),
            edges("types" -> s.fields.flatMap(f => TypeDependencies.names(f.tpe)).map(typ))
          )
        )
      }

    private def flows(): Unit =
      p.flows.foreach { f =>
        val calls = f.statements.flatMap(Parser.collectStmtCallees)
        val bodyTypes = TypeDependencies.literals(f.statements, p.structs).map(typ)
        val contractTypes = f.contract.clauses.flatMap { c =>
          val ids = Set.newBuilder[String]
          TypeDependencies.visit(c.predicate) { case t: FormosaType => ids ++= TypeDependencies.names(t) }
          ids.result().map(typ)
        }
        val finite = f.inputs.collect { case Port(_, t: FormosaType.Finite) => typ(t.id) }
        add(
          Declaration(
            call(f.name),
            "flow",
            sources.flows.get(f.name),
            Map("signature" -> hash((f.inputs, f.output, f.effectiveEffects)), "body" -> hash(f.statements)) ++
              contractParts(f.contract),
            edges(
              "types" -> (types(f.output :: f.inputs) ++ bodyTypes),
              "calls" -> calls.map(call),
              "contract" -> contractTypes
            ),
            matches = coverage(f.statements),
            enumInputs = if finite.size == f.inputs.size then finite else Nil
          )
        )
        tests(f.name, f.tests)
      }

    private def blocks(): Unit =
      p.blocks.foreach { b =>
        val (kind, refs, body) = b.kind match
          case BlockKind.StaticAsset(_, _, content) => ("staticAsset", AssetReferences.extract(content), content)
          case BlockKind.Asset(_, _)                => ("asset", Nil, b.effectivePromptTemplate.canonical)
          case BlockKind.Function =>
            (if b.isEffect then "effect" else "block", Nil, b.effectivePromptTemplate.canonical)
        val generated = kind != "staticAsset"
        val (artifact, proof) = if generated then storage.references(b, p.structs) else (None, None)
        val selected = if generated then backend.generationStructs(b, p.structs) else Nil
        val configuration = Option.when(proof.isDefined && b.contract.clauses.nonEmpty)(
          "verifier" -> hash(verifier.configuration)
        )
        add(
          Declaration(
            call(b.name),
            kind,
            sources.blocks.get(b.name),
            Map(
              "signature" -> hash((b.inputs, b.output, b.effectiveEffects, BlockKind.assetTarget(b.kind))),
              (if generated then "prompt" else "content") -> hash(body)
            ) ++ contractParts(b.contract) ++ configuration,
            edges(
              "types" -> types(b.output :: b.inputs),
              "assets" -> refs.map(call),
              "generation" -> (selected.map(s => typ(s.name)) ++ b.tests.map(t => testId(b.name, t.name)))
            ),
            generation = Option.when(generated)(BlockDigests.defDigest(b, p.structs, backend)),
            artifact = artifact,
            proof = proof
          )
        )
        tests(b.name, b.tests)
      }

    private def otherCallables(): Unit =
      p.builtins.foreach { b =>
        add(
          Declaration(
            call(b.name),
            "builtin",
            sources.builtins.get(b.name),
            Map("signature" -> hash(b)),
            edges("types" -> types(b.output :: b.inputs))
          )
        )
      }
      p.generatedCallables.foreach { g =>
        add(
          Declaration(
            call(g.name),
            "generated",
            sources.generatedCallables.get(g.name),
            Map("definition" -> hash(g)),
            edges("types" -> types(g.output :: g.inputs))
          )
        )
      }

    def build(): List[Declaration] =
      constants()
      typesAndFields()
      flows()
      blocks()
      otherCallables()
      all.result()

  /** Surface fingerprints are compared only against other surface fingerprints on a failed semantic build. */
  private def rawNodes(raw: RawProgramDef): List[Declaration] =
    val s = raw.sources
    def node(id: String, kind: String, source: Option[SourceRef], value: Any, variants: List[String] = Nil) =
      Declaration(id, kind, source, Map("source" -> hash(value)), variants = variants)
    def tests(owner: String, values: List[CallableTest]) =
      values.map(t => node(testId(owner, t.name), "test", s.tests.get(owner -> t.name), t))
    raw.constants.map(c => node(const(c.name), "const", Some(c.source), c.value)) ++
      raw.enums.map(e => node(typ(e.id), "enum", s.enums.get(e.id), e.variants, e.variants.toList)) ++
      raw.structs.map(t => node(typ(t.name), "struct", s.structs.get(t.name), t)) ++
      raw.rawFlows.flatMap(f =>
        node(call(f.name), "flow", s.flows.get(f.name), f.copy(tests = Nil)) ::
          tests(f.name, f.tests)
      ) ++
      raw.blocks.flatMap { b =>
        val definition = b.definition.copy(tests = Nil)
        val value = if b.clauses.isEmpty then definition else (definition, b.clauses)
        node(call(b.name), "block", s.blocks.get(b.name), value) :: tests(b.name, b.definition.tests)
      } ++
      raw.builtins.map(b => node(call(b.name), "builtin", s.builtins.get(b.name), b)) ++
      raw.assets.map(a => node(call(a.name), "generated", s.generatedCallables.get(a.name), a)) ++
      raw.derives.flatMap(d => d.generatedNames.map(n => node(call(n), "generated", s.generatedCallables.get(n), d)))
