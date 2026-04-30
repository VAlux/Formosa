import lang.model.flow.{FlowExpr, FlowLiteral, FlowStmt}
import lang.model.test.{TestAssertion, TestCompareOp, TestStmt}
import lang.model.{BlockDef, FormosaType}
import lang.{
  CallId,
  CallableTest,
  FieldDef,
  FlowBinding,
  Port,
  StructDef
}
import prompt.GoGenerationPrompt

class GoGenerationPromptSuite extends munit.FunSuite:

  test("renderUser interpolates scalar placeholders into the description"):
    val block = BlockDef(
      name = "greet",
      inputs = List(Port("name", FormosaType.String)),
      output = Port("result", FormosaType.String),
      description = "Return a greeting for ${name}.",
      tests = Nil
    )

    val rendered = GoGenerationPrompt.renderUser(block)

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

    val rendered = GoGenerationPrompt.renderUser(block, List(userStruct))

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

    val rendered = GoGenerationPrompt.renderUser(block)

    assert(rendered.contains("- Description: Keep ${name} literal while using <name:string>."))

  test("renderUser prefers concrete interpolation examples from block tests"):
    val idsStruct = StructDef(
      "TodoDomIds",
      List(
        FieldDef("taskInput", FormosaType.String),
        FieldDef("taskAdd", FormosaType.String)
      )
    )
    val block = BlockDef(
      name = "renderTodoShell",
      inputs = List(Port("ids", FormosaType.Named("TodoDomIds"))),
      output = Port("body", FormosaType.String),
      description = "Use ids `${ids.taskInput}` and `${ids.taskAdd}` in the markup.",
      tests = List(
        CallableTest(
          "shell is not empty",
          List(
            TestStmt.Expect(
              TestAssertion.Compare(
                FlowExpr.Call(
                  CallId("renderTodoShell_test"),
                  "renderTodoShell",
                  List(
                    FlowExpr.StructLiteral(
                      List(
                        "taskInput" -> FlowExpr.Literal(FlowLiteral.Str("task-input")),
                        "taskAdd" -> FlowExpr.Literal(FlowLiteral.Str("task-add"))
                      )
                    )
                  )
                ),
                TestCompareOp.Neq,
                FlowExpr.Literal(FlowLiteral.Str(""))
              ),
              """expect renderTodoShell(ids={"taskInput":"task-input","taskAdd":"task-add"}) != """""
            )
          )
        )
      )
    )

    val rendered = GoGenerationPrompt.renderUser(block, List(idsStruct))

    assert(rendered.contains("""- Description: Use ids `"task-input"` and `"task-add"` in the markup."""))

  test("renderUser resolves concrete interpolation examples through test setup bindings"):
    val idsStruct = StructDef("TodoDomIds", List(FieldDef("taskInput", FormosaType.String)))
    val block = BlockDef(
      name = "renderTodoShell",
      inputs = List(Port("ids", FormosaType.Named("TodoDomIds"))),
      output = Port("body", FormosaType.String),
      description = "Use `${ids.taskInput}` in the markup.",
      tests = List(
        CallableTest(
          "shell is not empty",
          List(
            TestStmt.Flow(
              FlowStmt.Let(
                FlowBinding(
                  "sampleIds",
                  FlowExpr.StructLiteral(List("taskInput" -> FlowExpr.Literal(FlowLiteral.Str("task-input"))))
                )
              )
            ),
            TestStmt.Expect(
              TestAssertion.Compare(
                FlowExpr.Call(
                  CallId("renderTodoShell_test"),
                  "renderTodoShell",
                  List(FlowExpr.Var("sampleIds"))
                ),
                TestCompareOp.Neq,
                FlowExpr.Literal(FlowLiteral.Str(""))
              ),
              """expect renderTodoShell(sampleIds) != """""
            )
          )
        )
      )
    )

    val rendered = GoGenerationPrompt.renderUser(block, List(idsStruct))

    assert(rendered.contains("""- Description: Use `"task-input"` in the markup."""))
