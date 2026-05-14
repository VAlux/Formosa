import lang.model.{AssetContentType, BlockDef, BlockKind, FormosaType, PromptTemplate}
import lang.Port
import testsupport.TestSupport.DummyBackend
import versioning.cas.BlockDigests

class BlockDigestsSuite extends munit.FunSuite:

  test("prompt interpolation semantics participate in block digests"):
    val base = BlockDef(
      name = "greet",
      inputs = List(Port("name", FormosaType.String)),
      output = Port("result", FormosaType.String),
      description = "Greet ${name}.",
      tests = Nil
    )
    val changed = base.copy(description = "Greet ${name} warmly.")

    assertNotEquals(BlockDigests.defDigest(base, backend = DummyBackend), BlockDigests.defDigest(changed, backend = DummyBackend))

  test("escaped interpolation markers stabilize to the same canonical prompt template"):
    val escaped = BlockDef(
      name = "templateA",
      inputs = List(Port("name", FormosaType.String)),
      output = Port("result", FormosaType.String),
      description = """Keep \${name} literal.""",
      tests = Nil
    )
    val plain = BlockDef(
      name = "templateA",
      inputs = List(Port("name", FormosaType.String)),
      output = Port("result", FormosaType.String),
      description = "Keep ${name} literal.",
      promptTemplate = PromptTemplate(List(lang.PromptPart.Text("Keep ${name} literal."))),
      tests = Nil
    )

    assertEquals(escaped.effectivePromptTemplate.canonical, plain.effectivePromptTemplate.canonical)
    assertEquals(BlockDigests.defDigest(escaped, backend = DummyBackend), BlockDigests.defDigest(plain, backend = DummyBackend))

  test("block kind, content type, and output path participate in digest"):
    val base = BlockDef(
      name = "indexHtml",
      inputs = Nil,
      output = Port("body", FormosaType.String),
      description = "Produce an HTML document.",
      tests = Nil,
      kind = BlockKind.Asset(AssetContentType.Html, "")
    )
    val differentContentType = base.copy(kind = BlockKind.Asset(AssetContentType.Css, ""))
    val differentOutputPath = base.copy(kind = BlockKind.Asset(AssetContentType.Html, "web"))
    val asFunction = base.copy(kind = BlockKind.Function)

    assertNotEquals(BlockDigests.defDigest(base, backend = DummyBackend), BlockDigests.defDigest(differentContentType, backend = DummyBackend))
    assertNotEquals(BlockDigests.defDigest(base, backend = DummyBackend), BlockDigests.defDigest(differentOutputPath, backend = DummyBackend))
    assertNotEquals(BlockDigests.defDigest(base, backend = DummyBackend), BlockDigests.defDigest(asFunction, backend = DummyBackend))

  test("static asset content participates in digest"):
    def staticAsset(content: String) = BlockDef(
      name = "appShell",
      inputs = Nil,
      output = Port("body", FormosaType.String),
      description = "",
      tests = Nil,
      kind = BlockKind.StaticAsset(AssetContentType.Html, "web", content)
    )
    val a = staticAsset("<p>one</p>\n")
    val b = staticAsset("<p>two</p>\n")
    val aAgain = staticAsset("<p>one</p>\n")

    assertNotEquals(BlockDigests.defDigest(a, backend = DummyBackend), BlockDigests.defDigest(b, backend = DummyBackend))
    assertEquals(BlockDigests.defDigest(a, backend = DummyBackend), BlockDigests.defDigest(aAgain, backend = DummyBackend))
