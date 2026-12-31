package lang

import lang.types.Need
import lang.model.*
import lang.model.flow.*
import lang.model.flow.Flow.StructDef

/** Complete parsed and normalized program model.
  *
  * `flows` is the source-facing structured AST and is the default representation for developer-facing inspection.
  * `orderedFlows` is the ANF-like semantic/codegen IR used by code generation. Both contain only concrete types.
  * `genericTests` has a flow without a body for each generic flow that has tests.
  */
final case class ProgramDef(
    structs: List[StructDef] = Nil,
    staticAssets: List[StaticAssetDef],
    builtins: List[BuiltinDef] = Nil,
    generatedCallables: List[GeneratedCallableDef] = Nil,
    flows: List[Flow] = Nil,
    orderedFlows: List[OrderedFlow] = Nil,
    sources: ProgramSources = ProgramSources.empty,
    enums: List[FormosaType.Finite] = Nil,
    constants: List[ConstantDef] = Nil,
    source: SourceDefs = SourceDefs(),
    genericTests: List[Flow] = Nil
)

/** Checked declarations as they were written. A generic flow or struct appears once here, while [[ProgramDef]] has a
  * concrete copy for each set of types in use.
  *
  * @param needs
  *   what each generic flow needs from its types, by name
  */
final case class SourceDefs(
    flows: List[Flow] = Nil,
    structs: List[StructDef] = Nil,
    needs: Map[String, List[Need]] = Map.empty
)
