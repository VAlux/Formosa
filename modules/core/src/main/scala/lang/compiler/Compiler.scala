package lang.compiler

import lang.model.flow.OrderedFlow
import lang.model.flow.Flow.StructDef
import lang.model.{StaticAssetDef, BuiltinDef, GeneratedCallableDef, FormosaType}

import java.nio.file.Path

/** Backend-neutral inputs required to build one Formosa program artifact. */
case class LinkerContext(
    flow: OrderedFlow,
    assets: Map[String, StaticAssetDef],
    builtinDefs: Map[String, BuiltinDef],
    generatedDefs: Map[String, GeneratedCallableDef] = Map.empty,
    allFlows: Map[String, OrderedFlow],
    structs: List[StructDef] = Nil,
    outputDir: Path,
    artifactName: String,
    sources: lang.ProgramSources = lang.ProgramSources.empty,
    enums: List[FormosaType.Finite] = Nil
)
