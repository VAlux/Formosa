import lang.ast.ASTToolkit

class ASTToolkitSuite extends munit.FunSuite:

  test("renders WAT for binary i32 addition with locals"):
    val ast = ujson.Obj(
      "name" -> "addTwo",
      "params" -> ujson.Arr("i32", "i32"),
      "results" -> ujson.Arr("i32"),
      "locals" -> ujson.Arr("i32"),
      "ops" -> ujson.Arr(
        ujson.Obj("op" -> "local.get", "idx" -> 0),
        ujson.Obj("op" -> "local.get", "idx" -> 1),
        ujson.Obj("op" -> "add", "type" -> "i32")
      )
    )

    val expected =
      """(module
        |  (func (export "run") (param i32) (param i32) (result i32)
        |    (local i32)
        |    (local.get 0)
        |    (local.get 1)
        |    (i32.add)
        |  )
        |)""".stripMargin

    assertEquals(ASTToolkit.astToWat(ast), expected)

  test("formats consts and ops for f64 pipeline"):
    val ast = ujson.Obj(
      "name" -> "mulFloat",
      "params" -> ujson.Arr(),
      "results" -> ujson.Arr("f64"),
      "locals" -> ujson.Arr(),
      "ops" -> ujson.Arr(
        ujson.Obj("op" -> "const", "type" -> "f64", "value" -> 1.25),
        ujson.Obj("op" -> "const", "type" -> "f64", "value" -> 2.5),
        ujson.Obj("op" -> "mul", "type" -> "f64")
      )
    )

    val expected =
      """(module
        |  (func (export "run") (result f64)
        |    (f64.const 1.25)
        |    (f64.const 2.5)
        |    (f64.mul)
        |  )
        |)""".stripMargin

    assertEquals(ASTToolkit.astToWat(ast), expected)

  test("handles unsigned division and integer const formatting"):
    val ast = ujson.Obj(
      "name" -> "divUnsigned",
      "params" -> ujson.Arr("i64"),
      "results" -> ujson.Arr("i64"),
      "locals" -> ujson.Arr("i64", "i32"),
      "ops" -> ujson.Arr(
        ujson.Obj("op" -> "local.get", "idx" -> 0),
        ujson.Obj("op" -> "const", "type" -> "i64", "value" -> 5),
        ujson.Obj("op" -> "div_u", "type" -> "i64")
      )
    )

    val expected =
      """(module
        |  (func (export "run") (param i64) (result i64)
        |    (local i64) (local i32)
        |    (local.get 0)
        |    (i64.const 5)
        |    (i64.div_u)
        |  )
        |)""".stripMargin

    assertEquals(ASTToolkit.astToWat(ast), expected)

  test("omits result when none are provided"):
    val ast = ujson.Obj(
      "name" -> "sideEffectOnly",
      "params" -> ujson.Arr("i32", "i32"),
      "results" -> ujson.Arr(),
      "locals" -> ujson.Arr(),
      "ops" -> ujson.Arr(
        ujson.Obj("op" -> "local.get", "idx" -> 0),
        ujson.Obj("op" -> "local.get", "idx" -> 1),
        ujson.Obj("op" -> "sub", "type" -> "i32")
      )
    )

    val expected =
      """(module
        |  (func (export "run") (param i32) (param i32)
        |    (local.get 0)
        |    (local.get 1)
        |    (i32.sub)
        |  )
        |)""".stripMargin

    assertEquals(ASTToolkit.astToWat(ast), expected)

  test("supports local.set and local.tee for local mutation"):
    val ast = ujson.Obj(
      "name" -> "mutate",
      "params" -> ujson.Arr(),
      "results" -> ujson.Arr("i32"),
      "locals" -> ujson.Arr("i32"),
      "ops" -> ujson.Arr(
        ujson.Obj("op" -> "const", "type" -> "i32", "value" -> 5),
        ujson.Obj("op" -> "local.set", "idx" -> 0),
        ujson.Obj("op" -> "local.get", "idx" -> 0),
        ujson.Obj("op" -> "local.tee", "idx" -> 0)
      )
    )

    val expected =
      """(module
        |  (func (export "run") (result i32)
        |    (local i32)
        |    (i32.const 5)
        |    (local.set 0)
        |    (local.get 0)
        |    (local.tee 0)
        |  )
        |)""".stripMargin

    assertEquals(ASTToolkit.astToWat(ast), expected)
