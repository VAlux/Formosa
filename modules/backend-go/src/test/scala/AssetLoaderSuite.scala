import _root_.backend.go.GoBackend
import _root_.backend.go.source.GoSourceTemplateEngine
import lang.model.{AssetContentType, BlockDef, BlockKind, FormosaType}
import lang.Port

class AssetLoaderSuite extends munit.FunSuite:

  private def assetBlock(name: String, contentType: AssetContentType, outputPath: String): BlockDef =
    BlockDef(
      name = name,
      inputs = Nil,
      output = Port("body", FormosaType.String),
      description = "irrelevant",
      tests = Nil,
      kind = BlockKind.Asset(contentType, outputPath)
    )

  test("renderAssetLoader emits a Go function that reads the asset relative to the executable"):
    val source = GoSourceTemplateEngine.renderAssetLoader("indexHtml", "web/indexHtml.html")
    assert(source.contains("func indexHtml() string"), source)
    assert(source.contains("os.Executable()"), source)
    assert(source.contains("filepath.Dir(exe)"), source)
    assert(source.contains("\"web/indexHtml.html\""), source)
    assert(source.contains("os.ReadFile"), source)
    assert(source.contains("os.Exit(1)"), source)

  test("GoBackend.assetLoaderArtifact produces a single .go file named <block>_loader.go"):
    val block = assetBlock("indexHtml", AssetContentType.Html, "")
    val artifact = GoBackend.assetLoaderArtifact(block)
    assertEquals(artifact.files.map(_.path), List("indexHtml_loader.go"))
    assert(artifact.primaryContent.contains("func indexHtml() string"))
    assert(artifact.primaryContent.contains("\"indexHtml.html\""))
