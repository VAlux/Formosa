import lang.{BlockDef, FieldDef, FormosaType, Port, StructDef}
import prompt.CGenerationPrompt

class CGenerationPromptSuite extends munit.FunSuite:

  test("renderUser interpolates scalar placeholders into the description"):
    val block = BlockDef(
      name = "greet",
      inputs = List(Port("name", FormosaType.String)),
      output = Port("result", FormosaType.String),
      description = "Return a greeting for ${name}.",
      tests = Nil
    )

    val rendered = CGenerationPrompt.renderUser(block)

    assert(rendered.contains("- Description: Return a greeting for <name:string>."))

  test("renderUser interpolates structs and arrays into JSON-like prompt text"):
    val userStruct = StructDef("User", List(FieldDef("name", FormosaType.String), FieldDef("age", FormosaType.Int32)))
    val block = BlockDef(
      name = "summarize",
      inputs = List(
        Port("user", FormosaType.Named("User")),
        Port("tags", FormosaType.Array(FormosaType.String, 3))
      ),
      output = Port("result", FormosaType.String),
      description = "Summarize ${user} with ${tags}.",
      tests = Nil
    )

    val rendered = CGenerationPrompt.renderUser(block, List(userStruct))

    assert(
      rendered.contains(
        """- Description: Summarize {"name": <user.name:string>, "age": <user.age:int>} with {"size": 3, "items": [<tags[*]:string>]}."""
      )
    )

  test("renderUser preserves escaped interpolation markers as literal text"):
    val block = BlockDef(
      name = "template",
      inputs = List(Port("name", FormosaType.String)),
      output = Port("result", FormosaType.String),
      description = """Keep \${name} literal while using ${name}.""",
      tests = Nil
    )

    val rendered = CGenerationPrompt.renderUser(block)

    assert(rendered.contains("- Description: Keep ${name} literal while using <name:string>."))
