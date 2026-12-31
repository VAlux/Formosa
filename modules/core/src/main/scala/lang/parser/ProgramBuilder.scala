package lang.parser

import lang.*
import lang.compiler.AssetInliner
import lang.model.*
import lang.model.flow.{Flow, FlowExpr, FlowLiteral, FlowStmt, OrderedFlow}
import lang.model.flow.Flow.{CallableTest, FlowBinding, LoopBinding, StructDef}
import lang.source.{SourceTemplateEngine, TemplateProblem}
import lang.types.{ConcreteStructs, Signature, Specialized, Specializer, TypeChecker, TypeNeeds, TypeTable}
import lang.verification.{ContractTypeChecker, FlowContracts}

import scala.collection.mutable
import scala.collection.mutable.ListBuffer
import scala.util.control.NonFatal

/** Validates and desugars a [[RawProgramDef]] into a fully-typed [[ProgramDef]].
  *
  * Designed to be called once after the raw definitions from the entry file and all transitive imports have been
  * merged so that cross-file references are visible to every check. The builder accumulates diagnostics; a final
  * `Result.fromDiagnostics` decides whether the build succeeds.
  *
  * Phases (each method below maps to one phase):
  *   - full names for types and asset references
  *   - struct type checks
  *   - derive validation and generated struct synthesis
  *   - generated callable expansion (assets, derive encoders/decoders)
  *   - name-conflict and duplicate-name checks
  *   - builtin validation
  *   - flow lowering and per-flow validation
  *   - flow effect inference
  *   - test eligibility checks
  *   - flow normalization
  */
private[parser] final class ProgramBuilder(raw: RawProgramDef):
  import raw.{constants, derives, sources}

  private val diagnostics = ListBuffer.empty[Diagnostic]

  private def add(message: String, source: Option[SourceRef] = None): Unit =
    diagnostics += Diagnostic(DiagnosticDomain.parsing, message, source)

  private val modules = ModuleTable(raw.files)
  private val constantValues = constants.map(c => c.name -> c.value).toMap

  /** Resolves the names written in the file that contains `source`. */
  private def names(source: Option[SourceRef]): NameResolver =
    NameResolver(modules.scope(source), constantValues, typeParams.get, (message, at) => add(message, at.orElse(source)))

  private val domains = raw.enums.map(e => e.id -> e).toMap
  private val typeParams = raw.structs.map(s => s.name -> s.params).toMap ++ domains.view.mapValues(_ => Nil)
  private def resolve(tpe: FormosaType): FormosaType = tpe match
    case FormosaType.Named(name) => domains.getOrElse(name, tpe)
    case FormosaType.Array(element, size) => FormosaType.Array(resolve(element), size)
    case FormosaType.ListOf(element) => FormosaType.ListOf(resolve(element))
    case FormosaType.Applied(name, args) => FormosaType.Applied(name, args.map(resolve))
    case FormosaType.Function(in, out) => FormosaType.Function(in.map(resolve), resolve(out))
    case other => other
  private def port(p: Port, source: Option[SourceRef]): Port = p.copy(tpe = names(source).tpe(p.tpe, source))
  private val rawFlows = raw.rawFlows.map { f =>
    def typed(p: Port): Port =
      val source = sources.flows.get(f.name)
      p.copy(tpe = resolve(names(source).tpe(p.tpe, source, f.params)))
    def input(p: Port): Port =
      val source = sources.flows.get(f.name)
      if f.name.equalsIgnoreCase("Main") then typed(p)
      else p.copy(tpe = resolve(names(source).input(p.tpe, source, f.params)))
    f.copy(inputs = f.inputs.map(input), output = typed(f.output))
  }
  /** Structs as written, with their type parameters. */
  private val writtenStructs = raw.structs.map { s =>
    val source = sources.structs.get(s.name)
    s.copy(fields = s.fields.map(f => f.copy(tpe = resolve(names(source).tpe(f.tpe, source, s.params)))))
  }
  private val writtenBuiltins = raw.builtins.map { b =>
    val source = sources.builtins.get(b.name)
    b.copy(inputs = b.inputs.map(port(_, source)), output = port(b.output, source))
  }
  private val writtenAssets = raw.assets.map { a =>
    val source = sources.generatedCallables.get(a.name)
    val content = if a.templated then a.content.map(fullReferences(_, source)) else a.content
    a.copy(inputs = a.inputs.map(port(_, source)), content = content)
  }

  // Later phases see one ordinary struct for each set of type arguments. Only the type checker needs the originals.
  private val cyclic = structCycles.nonEmpty
  private val concrete = ConcreteStructs(if cyclic then Nil else writtenStructs, domains.keySet)
  private val structs = if cyclic then writtenStructs else concrete.simple
  private def concretePort(p: Port): Port = p.copy(tpe = concrete.concrete(p.tpe))
  private val builtins =
    writtenBuiltins.map(b => b.copy(inputs = b.inputs.map(concretePort), output = concretePort(b.output)))
  private val assets = writtenAssets.map(a => a.copy(inputs = a.inputs.map(concretePort)))
  rawFlows.filterNot(isTemplate).foreach(f => (f.output :: f.inputs).foreach(concretePort))

  private def isTemplate(flow: RawFlow): Boolean = Signature(flow.inputs, flow.output, flow.params).isTemplate

  /** Flows with an error in their body or tests. Later phases skip them. */
  private val broken = scala.collection.mutable.Set.empty[String]

  private def staticAssetSource(name: String): Option[SourceRef] = sources.staticAssets.get(name)

  /** An asset can include one from its own module without a prefix. */
  private def fullReferences(content: String, source: Option[SourceRef]): String =
    AssetReferences.rename(content, modules.scope(source).resolve(NameKind.Callable, _).full)
  private val staticAssets = raw.staticAssets.map { a =>
    val content = fullReferences(a.body.content, staticAssetSource(a.name))
    a.copy(body = a.body.copy(content = content))
  }

  private def visibleConstants(scope: NameScope, inputs: List[Port], label: Option[String]): Map[String, FlowLiteral] =
    val bound = inputs.map(_.name).toSet ++ label
    scope.spellings(NameKind.Constant, constantValues, bound) -- bound

  private def builtinSource(name: String): Option[SourceRef] = sources.builtins.get(name)
  private def generatedSource(name: String): Option[SourceRef] = sources.generatedCallables.get(name)
  private def flowSource(name: String): Option[SourceRef] = sources.flows.get(name)
  private def structSource(name: String): Option[SourceRef] = sources.structs.get(name)

  def build(): Result[ProgramDef] =
    modules.clashes.foreach { clash =>
      val source = clash.kind match
        case NameKind.Type => sources.enums.get(clash.name).orElse(structSource(clash.name))
        case _             => sources.callable(clash.name)
      add(clash.message, source)
    }
    validateConstants()
    validateTypeParams()
    validateStructFieldTypes()
    // Later phases follow struct fields, which has no end in a cycle.
    if reportStructCycles() then return Result.fromDiagnostics(diagnostics.toList, ProgramDef(staticAssets = Nil))

    val supportedDerives = derives.flatMap(d => DeriveFormat.byToken(d.format).map(d -> _))
    reportUnsupportedDerives()

    val derivedResultStructs = synthesizeDerivedResultStructs(supportedDerives)
    val allStructs = structs ++ derivedResultStructs ++ concrete.copies
    val allStructNames = allStructs.map(_.name).toSet
    val allStructMap = allStructs.map(s => s.name -> s).toMap

    val generatedCallables = buildGeneratedCallables(supportedDerives, allStructNames)
    validateDeriveConsistency(supportedDerives)
    validateNameConflicts(supportedDerives)

    validateBuiltins(allStructNames)

    if includedAssets.isDefined then validateAssetTemplates(generatedCallables, allStructs)

    val builtinMap = builtins.map(b => b.name -> b).toMap

    def containsEnum(t: FormosaType, seen: Set[String] = Set.empty): Boolean = resolve(t) match
      case _: FormosaType.Finite => true
      case FormosaType.Array(elem, _) => containsEnum(elem, seen)
      case FormosaType.ListOf(elem) => containsEnum(elem, seen)
      case FormosaType.Named(id) if !seen(id) =>
        allStructMap.get(id).exists(_.fields.exists(f => containsEnum(f.tpe, seen + id)))
      case _ => false
    raw.enums.groupBy(_.id).foreach { (name, declarations) =>
      if declarations.size > 1 || allStructNames(name) then
        add(s"Duplicate type '$name'", sources.enums.get(name))
    }
    val external = staticAssets.map(b => b.name -> (b.inputs, b.output)) ++
      builtins.map(b => b.name -> (b.inputs, b.output)) ++ generatedCallables.map(g => g.name -> (g.inputs, g.output))
    external.foreach { case (name, (inputs, output)) =>
      if (output :: inputs).exists(p => containsEnum(p.tpe)) then
        add(s"Enums are unsupported in builtin or generated signature '$name'", sources.callable(name))
    }
    rawFlows.filter(_.name.equalsIgnoreCase("Main")).foreach { f =>
      if (f.output :: f.inputs).exists(p => containsEnum(p.tpe)) then
        add("Main cannot use enum inputs or outputs", flowSource(f.name))
      f.inputs.filter(p => FormosaType.containsHtml(p.tpe, allStructMap)).foreach { p =>
        add(s"Main can't take html, because '${p.name}' comes from outside the program. Use string", flowSource(f.name))
      }
    }
    val written = writtenBuiltins.map(b => b.name -> (b.inputs, b.output)) ++ generatedCallables.map { g =>
      g.name -> (writtenAssets.find(_.name == g.name).fold(g.inputs)(_.inputs), g.output)
    }
    val signatures = (external ++ written).toMap.view.mapValues(Signature(_, _)).toMap ++
      rawFlows.map(f => f.name -> Signature(f.inputs, f.output, f.params))
    val writtenTypes = (writtenStructs ++ derivedResultStructs).map(s => s.name -> s).toMap
    val table = TypeTable(domains, writtenTypes, signatures)
    val checked = lowerRawFlows(table, allStructMap)
    val (needs, unmet) = TypeNeeds(table, checked).check()
    unmet.foreach(e => add(e.message, e.source))
    val flowsWithEffects = inferFlowEffects(checked, builtinMap)

    validateFlowTests(flowsWithEffects)

    val Specialized(flows, genericTests, origins) = specialize(flowsWithEffects)
    val finalStructs = structs ++ derivedResultStructs ++ concrete.copies
    if diagnostics.isEmpty then validateGeneratedNames(finalStructs, flows, genericTests)
    val orderedFlows = normalizeFlows(flows)
    validateFlowPortTypes(flowsWithEffects, writtenTypes.keySet)

    Result.fromDiagnostics(
      diagnostics.toList,
      ProgramDef(
        finalStructs, staticAssets, builtins, generatedCallables, flows, orderedFlows,
        sources.copy(flows = sources.flows ++ origins.flatMap((copy, f) => flowSource(f).map(copy -> _))), raw.enums,
        constants, SourceDefs(flowsWithEffects, writtenStructs ++ derivedResultStructs, needs), genericTests
      )
    )

  private def validateConstants(): Unit =
    constants.groupBy(_.name).values.foreach { same =>
      same.tail.foreach { c =>
        val first = same.head.source
        add(s"Constant '${c.name}' is already defined at ${first.path}:${first.line}", Some(c.source))
      }
    }
    val declared = raw.enums.map(_.id) ++ structs.map(_.name) ++ staticAssets.map(_.name) ++ builtins.map(_.name) ++
      rawFlows.map(_.name) ++ assets.map(_.name) ++ derives.flatMap(_.generatedNames)
    constants.filter(c => declared.contains(c.name)).foreach { c =>
      add(s"Constant '${c.name}' has the same name as another declaration", Some(c.source))
    }

  /** Copies generic flows. Without any, flows with mistakes still go on, so that later phases can report theirs. */
  private def specialize(flows: List[Flow]): Specialized =
    val generic = typeParams.values.exists(_.nonEmpty) || rawFlows.exists(isTemplate)
    if !generic then Specialized(flows, Nil, Map.empty)
    else if diagnostics.nonEmpty then Specialized(Nil, Nil, Map.empty)
    else
      Specializer(concrete).run(flows) match
        case Right(result) => result.copy(flows = effectsOfCopies(result.flows))
        case Left(error) =>
          add(error.message, error.source)
          Specialized(Nil, Nil, Map.empty)

  /** A copy has the effects of the functions in it, which its source flow doesn't declare. */
  private def effectsOfCopies(flows: List[Flow]): List[Flow] =
    val byName = flows.map(f => f.name -> f).toMap
    val order = DeclarationOrder(flows.map(_.name), name => callees(byName(name))).names
    val builtinEffects = builtins.map(b => b.name -> b.effectiveEffects).toMap
    val known = order.foldLeft(Map.empty[String, Flow]) { (done, name) =>
      val flow = byName(name)
      val inferencer = EffectInferencer(builtinEffects, done.view.mapValues(_.effectiveEffects).toMap)
      val found = flow.statements.foldLeft(EffectSet.empty)((all, stmt) => all ++ inferencer.inferStmt(stmt))
      val declared = flow.declaredEffects.filter(_ == found)
      done + (name -> flow.copy(declaredEffects = declared, inferredEffects = found))
    }
    flows.map(f => known(f.name))

  private def callees(flow: Flow): List[String] =
    flow.statements.flatMap(CalleeCollector.collectStmtCallees).distinct.filter(_ != flow.name)

  private def validateTypeParams(): Unit =
    rawFlows.foreach(f => validateTypeParams(f.params, flowSource(f.name)))
    raw.structs.foreach(s => validateTypeParams(s.params, structSource(s.name)))

  private def validateTypeParams(params: List[String], source: Option[SourceRef]): Unit =
    val scope = modules.scope(source)
    params.find(p => scope.declares(NameKind.Type, p) || scope.declares(NameKind.Constant, p)).foreach { name =>
      add(s"Type parameter '$name' has the same name as another declaration", source)
    }

  /** Go names join the parts of `Pair<int, string>` with underscores, so another name can be the same. Types, callables
    * and values share the names there.
    */
  private def validateGeneratedNames(structs: List[StructDef], flows: List[Flow], tested: List[Flow]): Unit =
    val types = (structs.map(_.name) ++ raw.enums.map(_.id)).distinct
    val callables = (staticAssets.map(_.name) ++ builtins.map(_.name) ++ assets.map(_.name) ++
      derives.flatMap(_.generatedNames) ++ flows.map(_.name)).distinct
    val declared = types.map(name => name -> structSource(Flow.declaredName(name))) ++
      callables.map(name => name -> sources.callable(Flow.declaredName(name)))
    declared.groupBy((name, _) => Flow.joinedName(name)).values
      .filter(same => same.size > 1 && same.exists((name, _) => Flow.isCopy(name))).foreach { same =>
        val List((first, original), (second, source)) = same.sortBy((name, _) => !Flow.isCopy(name)).take(2): @unchecked
        add(s"'$first' and '$second' have the same name in generated code", source.orElse(original))
      }

    val copiedTypes = types.filter(Flow.isCopy)
    (flows ++ tested).foreach { flow =>
      val tests = flow.tests.flatMap(_.statements)
      val called = flow.statements.flatMap(CalleeCollector.collectStmtCallees) ++
        flow.tests.flatMap(CalleeCollector.collectTestCallees)
      val copies = (called.filter(Flow.isCopy) ++ copiedTypes).map(name => Flow.joinedName(name) -> name).toMap
      val values = mutable.LinkedHashMap.empty[String, Option[SourceRef]]
      def value(name: String, source: Option[SourceRef]) = if !values.contains(name) then values(name) = source
      if copies.nonEmpty then
        val place = flowSource(flow.name).orElse(flowSource(Flow.declaredName(flow.name)))
        (flow.output :: flow.inputs).foreach(p => value(p.name, place))
        TypeDependencies.visit((flow.statements, tests)) {
          case stmt @ FlowStmt.Let(FlowBinding(name, _, _)) => value(name, stmt.info.source.orElse(place))
          case FlowStmt.For(name, _, _, _, _, _)            => value(name, place)
          case FlowExpr.Lambda(params, _)                   => params.foreach(value(_, place))
          case LoopBinding(name, _, _)                      => value(name, place)
        }
        values.foreach { (name, source) =>
          copies.get(name).foreach(copy => add(s"'$name' and '$copy' have the same name in generated code", source))
        }
    }

  private def validateStructFieldTypes(): Unit =
    val names = writtenStructs.map(_.name).toSet
    writtenStructs.foreach { structDef =>
      structDef.fields.foreach { field =>
        if !FormosaType.isKnownType(field.tpe, names) then
          add(
            s"Unknown type '${field.tpe}' in struct '${structDef.name}.${field.name}'",
            structSource(structDef.name)
          )
      }
    }

  private def reportStructCycles(): Boolean =
    structCycles.foreach { cycle =>
      add(s"Struct '${cycle.head}' contains itself: ${cycle.mkString(" -> ")}", structSource(cycle.head))
    }
    cyclic

  private lazy val structCycles: List[List[String]] =
    val fields = writtenStructs.map(s => s.name -> s.fields.flatMap(f => TypeDependencies.names(f.tpe))).toMap
    DeclarationOrder(writtenStructs.map(_.name), fields).cycles

  private def reportUnsupportedDerives(): Unit =
    derives.foreach { derive =>
      if DeriveFormat.byToken(derive.format).isEmpty then
        add(
          s"Unsupported derive format '${derive.format}'; supported formats: ${DeriveFormat.supportedTokens}",
          deriveSource(derive)
        )
    }

  private def synthesizeDerivedResultStructs(supportedDerives: List[(RawDeriveDef, DeriveFormat)]): List[StructDef] =
    supportedDerives.flatMap { case (derive, format) =>
      derive.decoderName.map { _ =>
        StructDef(
          format.resultTypeName(derive.targetType),
          List(
            FieldDef("ok", FormosaType.Bool),
            FieldDef("value", FormosaType.Named(derive.targetType)),
            FieldDef("error", FormosaType.String)
          )
        )
      }
    }

  private def buildGeneratedCallables(
      supportedDerives: List[(RawDeriveDef, DeriveFormat)],
      allStructNames: Set[String]
  ): List[GeneratedCallableDef] =
    assets.flatMap(buildAssetCallable(_, allStructNames)) ++
      supportedDerives.flatMap(buildDeriveCallables)

  /** Complete content of each static asset. `None` when a reference is wrong, which is reported once. */
  private lazy val includedAssets: Option[Map[String, String]] =
    val contents = staticAssets.map(a => a.name -> a.body.content).toMap
    val unknown =
      for
        asset <- raw.staticAssets
        scope = modules.scope(staticAssetSource(asset.name))
        (written, offset) <- AssetReferences.positions(asset.body.content)
        ResolvedName(full, problem) = scope.resolve(NameKind.Callable, written)
        // Text such as `{{ user.name() }}` can belong to a script. Only the prefix of a module makes it a reference.
        reference = ModuleNames.moduleOf(written).forall(scope.isModule)
        message <- problem.orElse(
          Option.when(reference && !contents.contains(full))(s"Unknown static asset '$written' in '${asset.name}'")
        )
      yield Diagnostic(
        DiagnosticDomain.parsing,
        message,
        sources.inContent(asset.name, asset.body.content, offset)
      )
    val order = DeclarationOrder(staticAssets.map(_.name), name => AssetReferences.extract(contents(name)))
    val cycles = order.cycles.map { cycle =>
      val message = s"Static assets can't include each other in a cycle: ${cycle.mkString(" -> ")}"
      Diagnostic(DiagnosticDomain.parsing, message, sources.staticAssets.get(cycle.head))
    }
    diagnostics ++= unknown ++ cycles
    Option.when(unknown.isEmpty && cycles.isEmpty)(AssetInliner.expand(contents))

  private def buildAssetCallable(asset: RawAssetDef, allStructNames: Set[String]): Option[GeneratedCallableDef] =
    asset.inputs.foreach { port =>
      if port.tpe == FormosaType.Unit then
        add(s"'unit' is not a valid input type in asset '${asset.name}.${port.name}'", generatedSource(asset.name))
      if !FormosaType.isKnownType(port.tpe, allStructNames) then
        add(s"Unknown type '${port.tpe}' in asset '${asset.name}'", generatedSource(asset.name))
    }
    asset.content match
      case Some(content) =>
        val used = if asset.templated then AssetReferences.extract(content).toSet else Set.empty[String]
        val references = includedAssets.getOrElse(Map.empty).filter((name, _) => used(name))
        Some(GeneratedCallableDef.Asset(asset.name, asset.path, content, asset.inputs, asset.templated, references))
      case None =>
        add(
          s"Asset '${asset.name}' cannot be loaded when parsing source text without a file path",
          generatedSource(asset.name)
        )
        None

  private def buildDeriveCallables(
      pair: (RawDeriveDef, DeriveFormat)
  ): List[GeneratedCallableDef] =
    val (derive, format) = pair
    val structMap = structs.map(s => s.name -> s).toMap
    if !structMap.contains(derive.targetType) then
      add(s"${deriveLabel(format)} target '${derive.targetType}' must be a known struct", deriveSource(derive))
      Nil
    else
      if FormosaType.containsHtml(FormosaType.Named(derive.targetType), structMap) then
        add(s"${deriveLabel(format)} doesn't support html in '${derive.targetType}'. Use string", deriveSource(derive))
      val resultName = format.resultTypeName(derive.targetType)
      GeneratedCallableDef.DerivedEncoder(derive.encoderName, derive.targetType, format) ::
        derive.decoderName.toList.map(name =>
          GeneratedCallableDef.DerivedDecoder(name, derive.targetType, resultName, format)
        )

  private def validateDeriveConsistency(supportedDerives: List[(RawDeriveDef, DeriveFormat)]): Unit =
    val structMap = structs.map(s => s.name -> s).toMap
    supportedDerives.foreach { case (derive, format) =>
      val resultName = format.resultTypeName(derive.targetType)
      if derive.decoderName.nonEmpty && structMap.contains(resultName) then
        add(
          s"${deriveLabel(format)} result struct '$resultName' conflicts with an existing struct",
          deriveSource(derive)
        )
      if derive.decoderName.contains(derive.encoderName) then
        add(
          s"${deriveLabel(format)} generated names must be distinct: '${derive.encoderName}'",
          generatedSource(derive.encoderName)
        )
    }

  private def validateNameConflicts(supportedDerives: List[(RawDeriveDef, DeriveFormat)]): Unit =
    val generatedNames = assets.map(_.name) ++ derives.flatMap(_.generatedNames)
    val userCallableNames = staticAssets.map(_.name).toSet ++ builtins.map(_.name).toSet ++ rawFlows.map(_.name).toSet
    val structMap = structs.map(s => s.name -> s).toMap

    generatedNames.groupBy(identity).foreach { case (name, occurrences) =>
      if occurrences.size > 1 then
        add(s"Generated callable '$name' is defined more than once", generatedSource(name))
    }
    generatedNames.foreach { name =>
      if userCallableNames.contains(name) then
        add(
          s"Generated callable '$name' conflicts with an existing static asset, builtin, or flow",
          generatedSource(name)
        )
      if structMap.contains(name) then
        add(s"Generated callable '$name' conflicts with an existing struct", generatedSource(name))
    }

    val deriveResultNames = supportedDerives.flatMap { case (derive, format) =>
      derive.decoderName.map(_ => format.resultTypeName(derive.targetType))
    }
    deriveResultNames.groupBy(identity).foreach { case (name, occurrences) =>
      if occurrences.size > 1 then add(s"Derived result struct '$name' is defined more than once")
    }
    deriveResultNames.foreach { name =>
      if userCallableNames.contains(name) || generatedNames.contains(name) then
        add(s"Derived result struct '$name' conflicts with an existing callable or generated name")
    }

  private def validateBuiltins(allStructNames: Set[String]): Unit =
    builtins.foreach { builtin =>
      builtin.inputs.foreach { port =>
        if port.tpe == FormosaType.Unit then
          add(s"'unit' is not a valid input type in builtin '${builtin.name}.${port.name}'", builtinSource(builtin.name))
        if !FormosaType.isKnownType(port.tpe, allStructNames) then
          add(s"Unknown type '${port.tpe}' in builtin '${builtin.name}'", builtinSource(builtin.name))
      }
      if !FormosaType.isKnownType(builtin.output.tpe, allStructNames) then
        add(s"Unknown type '${builtin.output.tpe}' in builtin '${builtin.name}'", builtinSource(builtin.name))
      if builtin.declaredEffects.isEmpty && !BuiltinParser.purePrimitive(builtin.name) then
        add(s"Builtin '${builtin.name}' must declare non-empty @effects", builtinSource(builtin.name))
    }

  private def validateAssetTemplates(
      generatedCallables: List[GeneratedCallableDef],
      allStructs: List[StructDef]
  ): Unit =
    generatedCallables.foreach {
      case asset: GeneratedCallableDef.Asset if asset.templated =>
        // Checks the content as written, so that positions are right.
        val content = raw.assets.find(_.name == asset.name).flatMap(_.content).getOrElse(asset.content)
        def report(message: String, offset: Int): Unit =
          val source = sources.inContent(asset.name, content, offset).orElse(generatedSource(asset.name))
          add(s"Asset '${asset.name}': $message", source)
        val scope = modules.scope(generatedSource(asset.name))
        val references = AssetReferences.positions(content).map { (written, offset) =>
          (written, offset, scope.resolve(NameKind.Callable, written))
        }
        val hidden = references.flatMap((_, offset, name) => name.problem.map(_ -> offset))
        hidden.foreach(report)
        if hidden.isEmpty then
          val included = references.flatMap((as, _, name) => asset.references.get(name.full).map(as -> _)).toMap
          val written = asset.copy(content = content, references = included)
          for
            problems <- SourceTemplateEngine.compile(written, allStructs).left
            TemplateProblem(message, offset) <- problems
          do report(message, offset)
      case _ => ()
    }

  /** Checks each flow. A flow with errors stays in the result, so that its callers get none because of it. */
  private def lowerRawFlows(table: TypeTable, concreteStructs: Map[String, StructDef]): List[Flow] =
    val placement = FlowSemanticChecker(flowSource)
    rawFlows.flatMap { rawFlow =>
      try
        val source = flowSource(rawFlow.name)
        val scope = modules.scope(source)
        val before = diagnostics.size
        val lowered = names(source).flow(FlowParser.toFlowSource(rawFlow))
        if diagnostics.size > before then broken += rawFlow.name
        val misplaced = placement.check(lowered)
        val seen = table.seenBy(scope.view)
        val (body, errors) = TypeChecker(seen, lowered.name, mayCallItself(rawFlow)).flow(lowered)
        val tests = body.tests.map(checkFlowTest(seen, body, _))
        diagnostics ++= misplaced
        errors.foreach(e => add(e.message, e.source.orElse(flowSource(rawFlow.name))))
        val flow = body.copy(tests = tests)
        if errors.nonEmpty || misplaced.nonEmpty then
          broken += flow.name
          Some(flow)
        else if flow.isTemplate then
          val kind = if flow.params.nonEmpty then "A generic flow" else "A flow with a function input"
          rawFlow.clauses.headOption.foreach(c => add(s"$kind can't have contracts yet", Some(c.source)))
          Some(flow)
        else
          val label = rawFlow.outputLabel
          val bound = flow.inputs.map(_.name).toSet ++ label
          val enums = scope.spellings(NameKind.Type, domains, bound)
          val visible = visibleConstants(scope, flow.inputs, label)
          val ports = flow.copy(inputs = flow.inputs.map(concretePort), output = concretePort(flow.output))
          val contract = FlowContracts.check(ports, rawFlow.clauses, concreteStructs, enums, label, visible)
          Some(flow.copy(contract = contract))
      catch
        case error: FlowTypeError =>
          add(error.message, error.source.orElse(flowSource(rawFlow.name)))
          None
        case error: ContractTypeChecker.Error =>
          add(error.message, Some(error.source))
          None
        case NonFatal(error) =>
          add(Option(error.getMessage).getOrElse("Invalid flow"), flowSource(rawFlow.name))
          None
    }

  /** A termination measure without an invariant belongs to a recursive flow, not to a loop. */
  private def mayCallItself(flow: RawFlow): Boolean =
    val directives = flow.clauses.map(_.directive)
    directives.contains("decreases") && !directives.contains("invariant") && !flow.name.equalsIgnoreCase("Main")

  private def checkFlowTest(table: TypeTable, flow: Flow, test: CallableTest): CallableTest =
    val (checked, errors) = TypeChecker(table, flow.name, inTest = true).test(test)
    errors.foreach(e => add(e.message, e.source.orElse(testSource(flow.name, test, flowSource(flow.name)))))
    if errors.nonEmpty then broken += flow.name
    checked

  private def testSource(owner: String, test: CallableTest, fallback: Option[SourceRef]): Option[SourceRef] =
    sources.tests.get(owner -> test.name).orElse(fallback)

  /** Infers the effects of each flow after the flows that it calls, and compares them with `@effects`. The result keeps
    * the order of the source.
    */
  private def inferFlowEffects(
      flows: List[Flow],
      builtinMap: Map[String, BuiltinDef]
  ): List[Flow] =
    val builtinEffects = builtinMap.view.mapValues(_.effectiveEffects).toMap

    val byName = flows.map(f => f.name -> f).toMap
    val order = DeclarationOrder(flows.map(_.name), name => callees(byName(name)))
    order.cycles.foreach { cycle =>
      add(s"Flows can't call each other in a cycle: ${cycle.mkString(" -> ")}", flowSource(cycle.head))
      broken ++= cycle
    }
    val enriched = order.names.map(byName)
      .foldLeft((List.empty[Flow], Map.empty[String, EffectSet])) { case ((acc, visible), flow) =>
        val inferencer = EffectInferencer(builtinEffects, visible)
        val inferred = flow.statements.foldLeft(EffectSet.empty)((es, st) => es ++ inferencer.inferStmt(st))
        flow.declaredEffects.foreach { declared =>
          if inferred != declared then
            add(
              s"Flow '${flow.name}' declared @effects {${EffectSet.render(declared)}} " +
                s"do not match inferred effects {${EffectSet.render(inferred)}}",
              flowSource(flow.name)
            )
        }
        if inferred.nonEmpty || flow.declaredEffects.exists(_.nonEmpty) then
          flow.contract.clauses.foreach { clause =>
            add(s"Effectful flow '${flow.name}' cannot declare contracts", Some(clause.source))
          }
        val enriched = flow.copy(inferredEffects = inferred)
        (acc :+ enriched, visible + (flow.name -> enriched.effectiveEffects))
      }
      ._1
      .map(f => f.name -> f)
      .toMap
    flows.map(f => enriched(f.name))

  private def validateFlowTests(flowsWithEffects: List[Flow]): Unit =
    flowsWithEffects.foreach { flow =>
      if flow.tests.nonEmpty && flow.effectiveEffects.nonEmpty then
        add(s"Flow '${flow.name}' is effectful and cannot define tests", flowSource(flow.name))
    }

  private def validateFlowPortTypes(flowsWithEffects: List[Flow], allStructNames: Set[String]): Unit =
    flowsWithEffects.foreach { flow =>
      flow.inputs.foreach { port =>
        if port.tpe == FormosaType.Unit then
          add(s"'unit' is not a valid input type in flow '${flow.name}.${port.name}'", flowSource(flow.name))
        if !FormosaType.isKnownType(port.tpe, allStructNames) then
          add(s"Unknown type '${port.tpe}' in flow '${flow.name}'", flowSource(flow.name))
      }
      if !FormosaType.isKnownType(flow.output.tpe, allStructNames) then
        add(s"Unknown type '${flow.output.tpe}' in flow '${flow.name}'", flowSource(flow.name))
    }

  private def normalizeFlows(flowsWithEffects: List[Flow]): List[OrderedFlow] =
    flowsWithEffects.filterNot(f => broken(f.name)).flatMap { flow =>
      FlowNormalizer.normalize(flow, flowSource(flow.name)).map(FlowNormalizer.readUnusedBindings) match
        case Right(orderedFlow) => Some(orderedFlow)
        case Left(report) =>
          diagnostics ++= report.diagnostics
          None
    }

  private def deriveSource(derive: RawDeriveDef): Option[SourceRef] =
    generatedSource(derive.encoderName).orElse(derive.decoderName.flatMap(generatedSource))

  private def deriveLabel(format: DeriveFormat): String =
    s"${format.token.toUpperCase} derive"

private[parser] object ProgramBuilder:
  def build(raw: RawProgramDef): Result[ProgramDef] = ProgramBuilder(raw).build()
