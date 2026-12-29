package lang.model

import shared.Show

/** Named, typed input or output slot on a callable. */
final case class Port(name: String, tpe: FormosaType)

/** Content and location of a literal asset emitted alongside the executable. */
final case class StaticAssetContent(contentType: AssetContentType, outputPath: String, content: String)

/** The parameterless string loader for a static asset. */
final case class StaticAssetDef(name: String, output: Port, body: StaticAssetContent):
  val inputs: List[Port] = Nil

object StaticAssetDef:
  given Show[StaticAssetDef] with
    extension (asset: StaticAssetDef)
      override def show(): String = s"static asset ${asset.name}() -> ${asset.output.tpe.render}"
