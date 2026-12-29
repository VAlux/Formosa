package lang.model

import shared.Show

/** Named, typed input or output slot on a callable. */
final case class Port(name: String, tpe: FormosaType)

/** Literal content that becomes part of the executable. */
final case class StaticAssetContent(contentType: AssetContentType, content: String)

/** A callable without inputs that gives the content of a static asset. */
final case class StaticAssetDef(name: String, output: Port, body: StaticAssetContent):
  val inputs: List[Port] = Nil

object StaticAssetDef:
  given Show[StaticAssetDef] with
    extension (asset: StaticAssetDef)
      override def show(): String = s"static asset ${asset.name}() -> ${asset.output.tpe.render}"
