import lang.backend.{BackendId, GeneratedArtifact}
import lang.compiler.AssetInliner
import lang.model.{AssetContentType, BlockDef, BlockKind, FormosaType}
import lang.Port

class AssetInlinerSuite extends munit.FunSuite:

  private val backendId = BackendId("test")

  private def staticAsset(name: String, contentType: AssetContentType, content: String): BlockDef =
    BlockDef(
      name = name,
      inputs = Nil,
      output = Port("body", FormosaType.String),
      description = "",
      tests = Nil,
      kind = BlockKind.StaticAsset(contentType, "", content)
    )

  private def llmAsset(name: String, contentType: AssetContentType): BlockDef =
    BlockDef(
      name = name,
      inputs = Nil,
      output = Port("body", FormosaType.String),
      description = "",
      tests = Nil,
      kind = BlockKind.Asset(contentType, "")
    )

  private def functionBlock(name: String): BlockDef =
    BlockDef(
      name = name,
      inputs = Nil,
      output = Port("result", FormosaType.String),
      description = "",
      tests = Nil,
      kind = BlockKind.Function
    )

  private def artifact(name: String, ext: String, content: String): GeneratedArtifact =
    GeneratedArtifact.single(backendId, s"$name.$ext", content)

  test("expands ${other()} reference between two static assets"):
    val defs = Map(
      "outer" -> staticAsset("outer", AssetContentType.Html, "<html>${inner()}</html>"),
      "inner" -> staticAsset("inner", AssetContentType.Html, "<body>hi</body>")
    )
    val arts = Map(
      "outer" -> artifact("outer", "html", "<html>${inner()}</html>"),
      "inner" -> artifact("inner", "html", "<body>hi</body>")
    )
    val expanded = AssetInliner.expand(defs, arts)
    assertEquals(expanded("outer").primaryContent, "<html><body>hi</body></html>")
    assertEquals(expanded("inner").primaryContent, "<body>hi</body>")

  test("static asset can reference LLM asset crystallized content"):
    val defs = Map(
      "page" -> staticAsset("page", AssetContentType.Html, "<style>${styles()}</style>"),
      "styles" -> llmAsset("styles", AssetContentType.Css)
    )
    val arts = Map(
      "page" -> artifact("page", "html", "<style>${styles()}</style>"),
      "styles" -> artifact("styles", "css", "body { color: red; }")
    )
    val expanded = AssetInliner.expand(defs, arts)
    assertEquals(expanded("page").primaryContent, "<style>body { color: red; }</style>")
    assertEquals(expanded("styles").primaryContent, "body { color: red; }")

  test("expansion is transitive across multiple static assets"):
    val defs = Map(
      "top"    -> staticAsset("top", AssetContentType.Html, "[${mid()}]"),
      "mid"    -> staticAsset("mid", AssetContentType.Html, "(${leaf()})"),
      "leaf"   -> staticAsset("leaf", AssetContentType.Html, "X")
    )
    val arts = Map(
      "top"  -> artifact("top", "html", "[${mid()}]"),
      "mid"  -> artifact("mid", "html", "(${leaf()})"),
      "leaf" -> artifact("leaf", "html", "X")
    )
    val expanded = AssetInliner.expand(defs, arts)
    assertEquals(expanded("top").primaryContent, "[(X)]")

  test("multiple references in one body expand independently"):
    val defs = Map(
      "page" -> staticAsset("page", AssetContentType.Html, "${a()}/${b()}/${a()}"),
      "a"    -> staticAsset("a", AssetContentType.Html, "A"),
      "b"    -> staticAsset("b", AssetContentType.Html, "B")
    )
    val arts = Map(
      "page" -> artifact("page", "html", "${a()}/${b()}/${a()}"),
      "a"    -> artifact("a", "html", "A"),
      "b"    -> artifact("b", "html", "B")
    )
    val expanded = AssetInliner.expand(defs, arts)
    assertEquals(expanded("page").primaryContent, "A/B/A")

  test("whitespace inside the placeholder is tolerated"):
    val defs = Map(
      "page"  -> staticAsset("page", AssetContentType.Html, "[${  inner  (  )  }]"),
      "inner" -> staticAsset("inner", AssetContentType.Html, "X")
    )
    val arts = Map(
      "page"  -> artifact("page", "html", "[${  inner  (  )  }]"),
      "inner" -> artifact("inner", "html", "X")
    )
    val expanded = AssetInliner.expand(defs, arts)
    assertEquals(expanded("page").primaryContent, "[X]")

  test("placeholder without parens is left as literal text"):
    val defs = Map("page" -> staticAsset("page", AssetContentType.Html, "raw ${notACall} text"))
    val arts = Map("page" -> artifact("page", "html", "raw ${notACall} text"))
    val expanded = AssetInliner.expand(defs, arts)
    assertEquals(expanded("page").primaryContent, "raw ${notACall} text")

  test("cycle between two static assets is reported"):
    val defs = Map(
      "a" -> staticAsset("a", AssetContentType.Html, "${b()}"),
      "b" -> staticAsset("b", AssetContentType.Html, "${a()}")
    )
    val arts = Map(
      "a" -> artifact("a", "html", "${b()}"),
      "b" -> artifact("b", "html", "${a()}")
    )
    val error = intercept[RuntimeException](AssetInliner.expand(defs, arts))
    assert(error.getMessage.contains("cycle"), error.getMessage)

  test("self-reference is reported as a cycle"):
    val defs = Map("a" -> staticAsset("a", AssetContentType.Html, "${a()}"))
    val arts = Map("a" -> artifact("a", "html", "${a()}"))
    val error = intercept[RuntimeException](AssetInliner.expand(defs, arts))
    assert(error.getMessage.contains("cycle"), error.getMessage)

  test("unknown reference is reported"):
    val defs = Map("page" -> staticAsset("page", AssetContentType.Html, "${missing()}"))
    val arts = Map("page" -> artifact("page", "html", "${missing()}"))
    val error = intercept[RuntimeException](AssetInliner.expand(defs, arts))
    assert(error.getMessage.contains("unknown block 'missing'"), error.getMessage)

  test("reference to a non-asset (function) block is reported"):
    val defs = Map(
      "page" -> staticAsset("page", AssetContentType.Html, "${helper()}"),
      "helper" -> functionBlock("helper")
    )
    val arts = Map("page" -> artifact("page", "html", "${helper()}"))
    val error = intercept[RuntimeException](AssetInliner.expand(defs, arts))
    assert(error.getMessage.contains("non-asset"), error.getMessage)

  test("LLM asset content is not scanned for ${...} markers"):
    val defs = Map(
      "page" -> staticAsset("page", AssetContentType.Html, "${llm()}"),
      "llm"  -> llmAsset("llm", AssetContentType.Html)
    )
    val arts = Map(
      "page" -> artifact("page", "html", "${llm()}"),
      "llm"  -> artifact("llm", "html", "literal ${notExpanded()} value")
    )
    val expanded = AssetInliner.expand(defs, arts)
    assertEquals(expanded("page").primaryContent, "literal ${notExpanded()} value")
