import lang.compiler.AssetInliner

class AssetInlinerSuite extends munit.FunSuite:

  test("expands {{ other() }} reference between two static assets"):
    val defs = Map(
      "outer" -> "<html>{{ inner() }}</html>",
      "inner" -> "<body>hi</body>"
    )
    val expanded = AssetInliner.expand(defs)
    assertEquals(expanded("outer"), "<html><body>hi</body></html>")
    assertEquals(expanded("inner"), "<body>hi</body>")

  test("expansion is transitive across multiple static assets"):
    val defs = Map(
      "top"    -> "[{{ mid() }}]",
      "mid"    -> "({{ leaf() }})",
      "leaf"   -> "X"
    )
    val expanded = AssetInliner.expand(defs)
    assertEquals(expanded("top"), "[(X)]")

  test("multiple references in one body expand independently"):
    val defs = Map(
      "page" -> "{{ a() }}/{{ b() }}/{{ a() }}",
      "a"    -> "A",
      "b"    -> "B"
    )
    val expanded = AssetInliner.expand(defs)
    assertEquals(expanded("page"), "A/B/A")

  test("whitespace inside the placeholder is tolerated"):
    val defs = Map(
      "page"  -> "[{{  inner  (  )  }}]",
      "inner" -> "X"
    )
    val expanded = AssetInliner.expand(defs)
    assertEquals(expanded("page"), "[X]")

  test("other braces stay as they are"):
    val content = "`${render()} ${a}` {{ name }} {{ call(1) }} {{}}"
    assertEquals(AssetInliner.expand(Map("page" -> content))("page"), content)

  test("cycle between two static assets is reported"):
    val defs = Map(
      "a" -> "{{ b() }}",
      "b" -> "{{ a() }}"
    )
    val error = intercept[RuntimeException](AssetInliner.expand(defs))
    assert(error.getMessage.contains("cycle"), error.getMessage)

  test("self-reference is reported as a cycle"):
    val defs = Map("a" -> "{{ a() }}")
    val error = intercept[RuntimeException](AssetInliner.expand(defs))
    assert(error.getMessage.contains("cycle"), error.getMessage)

  test("unknown reference is reported"):
    val defs = Map("page" -> "{{ missing() }}")
    val error = intercept[RuntimeException](AssetInliner.expand(defs))
    assert(error.getMessage.contains("unknown asset 'missing'"), error.getMessage)
