package lang.parser

import lang.*
import lang.model.*
import lang.model.flow.{Flow, FlowLiteral, OrderedFlow}
import lang.model.flow.Flow.{CallableTest, StructDef}
import lang.source.SourceTemplateEngine
import lang.types.{Signature, TypeChecker, TypeTable}
import lang.verification.{Contract, ContractTypeChecker, FlowContracts}

import scala.collection.mutable.ListBuffer
import scala.util.control.NonFatal

/** Validates and desugars a [[RawProgramDef]] into a fully-typed [[ProgramDef]].
  *
  * Designed to be called once after the raw definitions from the entry file and all transitive imports have been
  * merged so that cross-file references are visible to every check. The builder accumulates diagnostics; a final
  * `Result.fromDiagnostics` decides whether the build succeeds.
  *
  * Phases (each method below maps to one phase):
  *   - constant names, block contracts and constants in block tests
  *   - struct type checks
  *   - derive validation and generated struct synthesis
  *   - generated callable expansion (assets, derive encoders/decoders)
  *   - name-conflict and duplicate-name checks
  *   - block / builtin / effect validation
  *   - flow lowering and per-flow validation
  *   - flow effect inference
  *   - test eligibility checks
  *   - flow normalization
  */
private[parser] final class ProgramBuilder(raw: RawProgramDef):
  import raw.{assets, builtins, constants, derives, sources}
  private val domains = raw.enums.map(e => e.id -> e).toMap
  private def resolve(tpe: FormosaType): FormosaType = tpe match
    case FormosaType.Named(name) => domains.getOrElse(name, tpe)
    case FormosaType.Array(element, size) => FormosaType.Array(resolve(element), size)
    case FormosaType.ListOf(element) => FormosaType.ListOf(resolve(element))
    case other => other
  private def port(p: Port): Port = p.copy(tpe = resolve(p.tpe))
  private val rawFlows = raw.rawFlows.map(f => f.copy(inputs = f.inputs.map(port), output = port(f.output)))
  private val structs = raw.structs.map(s => s.copy(fields = s.fields.map(f => f.copy(tpe = resolve(f.tpe)))))

  private val diagnostics = ListBuffer.empty[Diagnostic]

  /** Flows with an error in their body or tests. Later phases skip them. */
  private val broken = scala.collection.mutable.Set.empty[String]

  private val constantValues = constants.map(c => c.name -> c.value).toMap
  private val inliner = ConstantInliner(constantValues)
  private val blocks = raw.blocks.map { block =>
    val definition = block.definition
    definition.copy(tests = definition.tests.map(inliner.test), contract = blockContract(block))
  }

  private def blockContract(block: RawBlock): Contract =
    val (inputs, output) = (block.definition.inputs, block.definition.output)
    val visible = constantValues -- inputs.map(_.name) -- block.outputLabel
    try
      val clauses = block.clauses.map { case RawClause(directive, text, source) =>
        val result = Option.when(directive == "ensures")(output.tpe)
        val label = block.outputLabel
        directive -> ContractTypeChecker.check(text, source, inputs, result, outputLabel = label, constants = visible)
      }
      val (requires, ensures) = clauses.partition(_._1 == "requires")
      Contract(requires.map(_._2), ensures.map(_._2))
    catch
      case error: ContractTypeChecker.Error =>
        add(error.message, Some(error.source))
        Contract()

  private def blockSource(name: String): Option[SourceRef] = sources.blocks.get(name)
  private def builtinSource(name: String): Option[SourceRef] = sources.builtins.get(name)
  private def generatedSource(name: String): Option[SourceRef] = sources.generatedCallables.get(name)
  private def flowSource(name: String): Option[SourceRef] = sources.flows.get(name)
  private def structSource(name: String): Option[SourceRef] = sources.structs.get(name)

  private def add(message: String, source: Option[SourceRef] = None): Unit =
    diagnostics += Diagnostic(DiagnosticDomain.parsing, message, source)

  def build(): Result[ProgramDef] =
    validateConstants()
    validateStructFieldTypes()
    // Later phases follow struct fields, which has no end in a cycle.
    if reportStructCycles() then return Result.fromDiagnostics(diagnostics.toList, ProgramDef(blocks = Nil))

    val supportedDerives = derives.flatMap(d => DeriveFormat.byToken(d.format).map(d -> _))
    reportUnsupportedDerives()

    val derivedResultStructs = synthesizeDerivedResultStructs(supportedDerives)
    val allStructs = structs ++ derivedResultStructs
    val allStructNames = allStructs.map(_.name).toSet
    val allStructMap = allStructs.map(s => s.name -> s).toMap

    val generatedCallables = buildGeneratedCallables(supportedDerives, allStructNames)
    validateDeriveConsistency(supportedDerives)
    validateNameConflicts(supportedDerives)

    validateBlocks(allStructNames, allStructMap)
    validateBuiltins(allStructNames)
    val blocksWithEffects = validateBlockEffects()

    validateAssetTemplates(generatedCallables, allStructs)

    val blockMap = blocksWithEffects.map(b => b.name -> b).toMap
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
    val external = blocks.map(b => b.name -> (b.inputs, b.output)) ++
      builtins.map(b => b.name -> (b.inputs, b.output)) ++ generatedCallables.map(g => g.name -> (g.inputs, g.output))
    external.foreach { case (name, (inputs, output)) =>
      if (output :: inputs).exists(p => containsEnum(p.tpe)) then
        add(s"Enums are unsupported in block, builtin or generated signature '$name'", sources.callable(name))
    }
    rawFlows.filter(_.name.equalsIgnoreCase("Main")).foreach { f =>
      if (f.output :: f.inputs).exists(p => containsEnum(p.tpe)) then
        add("Main cannot use enum inputs or outputs", flowSource(f.name))
    }
    val signatures = external ++ rawFlows.map(f => f.name -> (f.inputs, f.output))
    val table = TypeTable(domains, allStructMap, signatures.toMap.view.mapValues(Signature(_, _)).toMap)
    val flows = lowerRawFlows(table)
    val flowsWithEffects = inferFlowEffects(flows, blockMap, builtinMap)

    val checkedBlocks = checkBlockTests(blocksWithEffects, table)
    validateFlowTests(flowsWithEffects)

    val orderedFlows = normalizeFlows(flowsWithEffects)
    validateFlowPortTypes(flowsWithEffects, allStructNames)

    Result.fromDiagnostics(
      diagnostics.toList,
      ProgramDef(
        allStructs, checkedBlocks, builtins, generatedCallables, flowsWithEffects, orderedFlows, sources, raw.enums,
        constants
      )
    )

  private def validateConstants(): Unit =
    constants.groupBy(_.name).values.foreach { same =>
      same.tail.foreach { c =>
        val first = same.head.source
        add(s"Constant '${c.name}' is already defined at ${first.path}:${first.line}", Some(c.source))
      }
    }
    val declared = raw.enums.map(_.id) ++ structs.map(_.name) ++ blocks.map(_.name) ++ builtins.map(_.name) ++
      rawFlows.map(_.name) ++ assets.map(_.name) ++ derives.flatMap(_.generatedNames)
    constants.filter(c => declared.contains(c.name)).foreach { c =>
      add(s"Constant '${c.name}' has the same name as another declaration", Some(c.source))
    }

  private def validateStructFieldTypes(): Unit =
    val names = structs.map(_.name).toSet
    structs.foreach { structDef =>
      structDef.fields.foreach { field =>
        if !FormosaType.isKnownType(field.tpe, names) then
          add(
            s"Unknown type '${field.tpe}' in struct '${structDef.name}.${field.name}'",
            structSource(structDef.name)
          )
      }
    }

  private def reportStructCycles(): Boolean =
    val fields = structs.map(s => s.name -> s.fields.flatMap(f => namedType(f.tpe))).toMap
    val cycles = DeclarationOrder(structs.map(_.name), fields).cycles
    cycles.foreach { cycle =>
      add(s"Struct '${cycle.head}' contains itself: ${cycle.mkString(" -> ")}", structSource(cycle.head))
    }
    cycles.nonEmpty

  private def namedType(tpe: FormosaType): Option[String] = tpe match
    case FormosaType.Named(id)         => Some(id)
    case FormosaType.Array(element, _) => namedType(element)
    case FormosaType.ListOf(element)   => namedType(element)
    case _                             => None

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

  private def buildAssetCallable(asset: RawAssetDef, allStructNames: Set[String]): Option[GeneratedCallableDef] =
    asset.inputs.foreach { port =>
      if port.tpe == FormosaType.Unit then
        add(s"'unit' is not a valid input type in asset '${asset.name}.${port.name}'", generatedSource(asset.name))
      if !FormosaType.isKnownType(port.tpe, allStructNames) then
        add(s"Unknown type '${port.tpe}' in asset '${asset.name}'", generatedSource(asset.name))
    }
    asset.content match
      case Some(content) =>
        Some(GeneratedCallableDef.Asset(asset.name, asset.path, content, asset.inputs, asset.templated))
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
    val userCallableNames = blocks.map(_.name).toSet ++ builtins.map(_.name).toSet ++ rawFlows.map(_.name).toSet
    val structMap = structs.map(s => s.name -> s).toMap

    generatedNames.groupBy(identity).foreach { case (name, occurrences) =>
      if occurrences.size > 1 then
        add(s"Generated callable '$name' is defined more than once", generatedSource(name))
    }
    generatedNames.foreach { name =>
      if userCallableNames.contains(name) then
        add(
          s"Generated callable '$name' conflicts with an existing block, builtin, or flow",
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

  private def validateBlocks(allStructNames: Set[String], allStructMap: Map[String, StructDef]): Unit =
    blocks.foreach { block =>
      rejectBytesInBlockSignature(block, allStructMap)
      block.inputs.foreach { port =>
        if port.tpe == FormosaType.Unit then
          add(s"'unit' is not a valid input type in block '${block.name}.${port.name}'", blockSource(block.name))
        if !FormosaType.isKnownType(port.tpe, allStructNames) then
          add(s"Unknown type '${port.tpe}' in block '${block.name}'", blockSource(block.name))
      }
      if !FormosaType.isKnownType(block.output.tpe, allStructNames) then
        add(s"Unknown type '${block.output.tpe}' in block '${block.name}'", blockSource(block.name))
      try PromptInterpolation.validateBlock(block, structs)
      catch
        case NonFatal(error) =>
          add(Option(error.getMessage).getOrElse("Invalid prompt interpolation"), blockSource(block.name))
    }

  private def rejectBytesInBlockSignature(block: BlockDef, allStructMap: Map[String, StructDef]): Unit =
    block.inputs.foreach { port =>
      if FormosaType.containsBytes(port.tpe, allStructMap) then
        add(s"Block '${block.name}' cannot use 'bytes' in input '${port.name}' in V1", blockSource(block.name))
    }
    if FormosaType.containsBytes(block.output.tpe, allStructMap) then
      add(s"Block '${block.name}' cannot use 'bytes' in output '${block.output.name}' in V1", blockSource(block.name))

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
      if builtin.declaredEffects.isEmpty then
        add(s"Builtin '${builtin.name}' must declare non-empty @effects", builtinSource(builtin.name))
    }

  /** Verifies effect-block / pure-block consistency and returns blocks enriched with their inferred effect set. */
  private def validateBlockEffects(): List[BlockDef] =
    blocks.map { block =>
      if block.isEffect && block.declaredEffects.forall(_.isEmpty) then
        add(s"Effect block '${block.name}' must declare @effects", blockSource(block.name))
      if !block.isEffect && block.declaredEffects.exists(_.nonEmpty) then
        add(
          s"Pure block '${block.name}' cannot declare @effects; use 'effect' instead",
          blockSource(block.name)
        )
      val inferredEffects =
        if block.isEffect then block.declaredEffects.getOrElse(EffectSet.empty) else EffectSet.empty
      if block.declaredEffects.exists(_ != inferredEffects) then
        add(
          s"Block '${block.name}' declared @effects {${block.declaredEffects.map(EffectSet.render).getOrElse("")}} " +
            s"do not match inferred effects {${EffectSet.render(inferredEffects)}}",
          blockSource(block.name)
        )
      block.copy(inferredEffects = inferredEffects)
    }

  private def validateAssetTemplates(
      generatedCallables: List[GeneratedCallableDef],
      allStructs: List[StructDef]
  ): Unit =
    generatedCallables.foreach {
      case asset: GeneratedCallableDef.Asset if asset.templated =>
        SourceTemplateEngine.validateAsset(asset, allStructs).foreach { message =>
          add(message, generatedSource(asset.name))
        }
      case _ => ()
    }

  /** Checks each flow. A flow with errors stays in the result, so that its callers get none because of it. */
  private def lowerRawFlows(table: TypeTable): List[Flow] =
    val placement = FlowSemanticChecker(flowSource)
    rawFlows.flatMap { rawFlow =>
      try
        val lowered = inliner(FlowParser.toFlowSource(rawFlow))
        val misplaced = placement.check(lowered)
        val (body, errors) = TypeChecker(table, lowered.name, mayCallItself(rawFlow)).flow(lowered)
        val tests = body.tests.map(checkFlowTest(table, body, _))
        diagnostics ++= misplaced
        errors.foreach(e => add(e.message, e.source.orElse(flowSource(rawFlow.name))))
        val flow = body.copy(tests = tests)
        if errors.nonEmpty || misplaced.nonEmpty then
          broken += flow.name
          Some(flow)
        else
          val label = rawFlow.outputLabel
          val contract = FlowContracts.check(flow, rawFlow.clauses, table.structs, domains, label, constantValues)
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
      blockMap: Map[String, BlockDef],
      builtinMap: Map[String, BuiltinDef]
  ): List[Flow] =
    val blockEffects = blockMap.view.mapValues(_.effectiveEffects).toMap
    val builtinEffects = builtinMap.view.mapValues(_.effectiveEffects).toMap

    val byName = flows.map(f => f.name -> f).toMap
    def callees(name: String): List[String] =
      byName(name).statements.flatMap(CalleeCollector.collectStmtCallees).distinct.filter(_ != name)
    val order = DeclarationOrder(flows.map(_.name), callees)
    order.cycles.foreach { cycle =>
      add(s"Flows can't call each other in a cycle: ${cycle.mkString(" -> ")}", flowSource(cycle.head))
      broken ++= cycle
    }
    val enriched = order.names.map(byName)
      .foldLeft((List.empty[Flow], Map.empty[String, EffectSet])) { case ((acc, visible), flow) =>
        val inferencer = EffectInferencer(blockEffects, builtinEffects, visible)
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

  /** Validates block tests and checks their types. Literals stay as written, so block digests don't change. */
  private def checkBlockTests(blocksWithEffects: List[BlockDef], table: TypeTable): List[BlockDef] =
    blocksWithEffects.map { block =>
      if block.tests.nonEmpty && block.effectiveEffects.nonEmpty then
        add(s"Block '${block.name}' is effectful and cannot define tests", blockSource(block.name))
      if block.tests.nonEmpty && hasBytesInSignature(block, table.structs) then
        add(s"Block '${block.name}' tests do not support 'bytes' in V1", blockSource(block.name))
      val tests = block.tests.map { test =>
        val source = testSource(block.name, test, blockSource(block.name))
        val invalid = CalleeCollector.collectTestCallees(test).filter(_ != block.name)
        if invalid.nonEmpty then
          add(
            s"Block test '${test.name}' may only call the enclosing block '${block.name}', " +
              s"found: ${invalid.toList.sorted.mkString(", ")}",
            source
          )
          test
        else
          val (checked, errors) = TypeChecker(table, block.name, inTest = true, widenLiterals = false).test(test)
          errors.foreach(e => add(e.message, e.source.orElse(source)))
          if errors.isEmpty && usesEnum(checked) then add("Enums are unsupported in generated block tests", source)
          checked
      }
      block.copy(tests = tests)
    }

  private def usesEnum(test: CallableTest): Boolean =
    var found = false
    TypeDependencies.visit(test) { case _: FlowLiteral.Variant => found = true }
    found

  private def hasBytesInSignature(block: BlockDef, allStructMap: Map[String, StructDef]): Boolean =
    block.inputs.exists(p => FormosaType.containsBytes(p.tpe, allStructMap)) ||
      FormosaType.containsBytes(block.output.tpe, allStructMap)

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
