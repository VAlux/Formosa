import lang.model.{BlockDef, FormosaType, PromptTemplate}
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
