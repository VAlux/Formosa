import runtime.GoRuntimeLibrary
import _root_.backend.go.source.GoSourceTemplateEngine
import lang.ProgramDef
import lang.compiler.{GoToolchain, StructuredFlowGoGenerator, TestHarnessGenerator}
import lang.parser.Parser
import testsupport.TestSupport.*

import scala.util.Random

/** Whatever the type checker accepts must compile. Writes random programs that follow its rules, and builds them once.
  * FORMOSA_RANDOM_SEED selects other programs.
  */
class RandomProgramSuite extends munit.FunSuite:
  private val seed = sys.env.get("FORMOSA_RANDOM_SEED").fold(20261228L)(_.toLong)
  private val flowCount = 80
  private val genericCount = 16

  private val declarations =
    """enum Color
      |  Red
      |  Green
      |
      |struct Point
      |  a: int
      |  b: long
      |
      |struct Pair
      |  a: int
      |  b: int
      |
      |struct Nested
      |  point: Point
      |  items: list<Pair>
      |  shades: [Color: 2]
      |
      |""".stripMargin

  private val structs = Map(
    "Point" -> List("a" -> "int", "b" -> "long"),
    "Pair" -> List("a" -> "int", "b" -> "int"),
    "Nested" -> List("point" -> "Point", "items" -> "list<Pair>", "shades" -> "[Color: 2]")
  )
  private val numbers = List("int", "long", "float", "double")
  private val arrays = Map("[long: 3]" -> ("long", 3), "[Color: 2]" -> ("Color", 2))
  private val types = numbers ++ List("bool", "string", "Color") ++ structs.keys.toList.sorted ++
    List("list<int>", "list<double>", "list<Pair>", "list<long>", "list<list<long>>", "[long: 3]", "[Color: 2]")

  /** Name of a flow without inputs that gives a value of this type. */
  private def maker(tpe: String): String = s"make${types.indexOf(tpe)}"

  private def element(list: String): String = list.stripPrefix("list<").stripSuffix(">")

  private val genericResults = List("T", "bool", "string", "list<T>")

  /** Generic flows with operators on `T`. Each of them accepts every number type, and can call earlier ones. */
  private def genericFlows(random: Random): List[String] =
    def pick[A](items: A*): A = items(random.nextInt(items.size))
    List.tabulate(genericCount) { i =>
      def call(result: String, depth: Int): Option[String] =
        val earlier = (0 until i).filter(j => genericResults(j % genericResults.size) == result)
        Option.when(earlier.nonEmpty)(s"g${pick(earlier*)}(${value(depth)}, ${value(depth)}, ${list(depth)})")
      // Each value shows that it is a T. A number alone would be an int.
      def value(depth: Int): String =
        if depth <= 0 then pick("a", "b")
        else
          val next = depth - 1
          random.nextInt(6) match
            case 0 => s"(${value(next)} ${pick("+", "-", "*", "/")} ${value(next)})"
            case 1 => s"(${value(next)} ${pick("+", "-", "*", "/")} ${random.nextInt(9)})"
            case 2 => s"-(${value(next)})"
            case 3 => s"(if ${bool(next)} then ${value(next)} else ${pick(value(next), "(2 - 1)")})"
            case 4 => s"${list(next)}.fold(${value(next)}, (total, x) => total + x * ${value(next)})"
            case _ => call("T", next).getOrElse(value(next))
      def bool(depth: Int): String =
        val next = depth - 1
        random.nextInt(4) match
          case 0 if depth > 0 => call("bool", next).getOrElse("a == b")
          case 1 if depth > 0 => s"(${list(next)} == ${list(next)})"
          case _              => s"(${value(next)} ${pick("<", "<=", ">", ">=", "==", "!=")} ${value(next)})"
      def list(depth: Int): String =
        val next = depth - 1
        if depth <= 0 then "xs"
        else
          random.nextInt(5) match
            case 0 => s"list<T>[${value(next)}, 1]"
            case 1 => s"(${list(next)} + [${value(next)}])"
            case 2 => s"${list(next)}.sortBy(x => x * ${value(next)})"
            case 3 => s"${list(next)}.map(x => x + ${value(next)})"
            case _ => call("list<T>", next).getOrElse("xs")
      val result = genericResults(i % genericResults.size)
      val body = result match
        case "T"      => value(3)
        case "bool"   => bool(3)
        case "string" => s"f\"{(${value(2)})}\""
        case _        => list(3)
      s"flow g$i<T>(a: T, b: T, xs: list<T>) -> out: $result\n  out = $body\n"
    }

  /** @param known whether the context supplies the type. Otherwise the expression has to show it. */
  private final class Writer(random: Random, calls: Map[String, List[String]]):
    private var names = 0

    private def pick[A](items: Seq[A]): A = items(random.nextInt(items.size))

    def fresh(): String =
      names += 1
      s"v$names"

    private def literal(tpe: String): String = tpe match
      case "float" | "double" if random.nextBoolean() => s"${random.nextInt(9)}.5"
      case "bool"                                     => random.nextBoolean().toString
      case "string"                                   => "\"s\""
      case "Color"                                    => s"Color.${pick(List("Red", "Green"))}"
      case _                                          => random.nextInt(9).toString

    private def number(tpe: String): Boolean = numbers.contains(tpe)

    def expr(tpe: String, scope: Map[String, String], depth: Int, known: Boolean): String =
      def next(t: String, typed: Boolean = true) = expr(t, scope, depth - 1, typed)

      /** Two operands of one type. The first one that isn't only a literal decides it, so that one shows the type. */
      def two(t: String): (String, String) =
        if number(t) && random.nextInt(3) == 0 then (literal(t), next(t, typed = false))
        else (next(t, typed = false), next(t))

      val named = scope.toList.collect { case (name, `tpe`) => name }.sorted
      val simple: List[() => String] = List(() => s"${maker(tpe)}()") ++
        Option.when(named.nonEmpty)(() => pick(named)).toList ++
        Option.when(
          !structs.contains(tpe) && !tpe.contains("[") && !tpe.startsWith("list<") && (known || !number(
            tpe
          ) || tpe == "int")
        )(() => literal(tpe)) ++
        Option.when(tpe.startsWith("list<"))(() => if known then "[]" else s"$tpe[]") ++
        Option.when(known && arrays.contains(tpe))(() =>
          val (item, size) = arrays(tpe)
          List.fill(size)(literal(item)).mkString("[", ", ", "]")
        ) ++
        Option.when(known && structs.contains(tpe))(() =>
          structs(tpe).map((name, t) => s"$name: ${expr(t, scope, 0, known = true)}").mkString("{", ", ", "}")
        )
      if depth <= 0 then pick(simple)()
      else
        val composed: List[() => String] =
          List(() => s"(if ${next("bool")} then ${next(tpe, known)} else ${next(tpe)})") ++
            calls
              .getOrElse(tpe, Nil)
              .map(name => () => s"$name(${next("Nested")}, ${next("long")}, ${next("list<int>")})") ++
            generic(tpe).map { (name, t) => () =>
              // The first value shows the type, and the others follow it.
              s"$name(${next(t, typed = false)}, ${next(t)}, list<$t>[${next(t)}])"
            } ++
            structs.toList.sortBy(_._1).flatMap { (struct, fields) =>
              fields.collect { case (field, `tpe`) => () => s"${next(struct, typed = false)}.$field" }
            } ++
            Option.when(types.contains(s"list<$tpe>"))(() => s"list<$tpe>[${next(tpe)}, ${next(tpe)}][1]") ++
            Option.when(types.contains(s"list<$tpe>") || number(tpe))(() =>
              val body = expr(tpe, scope + ("total" -> tpe) + ("x" -> "int"), depth - 1, known = true)
              s"list<int>[1, ${next("int")}].fold(${next(tpe, typed = known)}, (total, x) => $body)"
            ) ++
            (tpe match
              case t if number(t) =>
                val (a, b) = two(t)
                List(() => s"($a ${pick(List("+", "-", "*", "/"))} $b)", () => s"-(${next(t, typed = false)})")
              case "bool" =>
                val t = pick(numbers)
                val (a, b) = two(t)
                val value = pick(types)
                List(
                  () => s"(${next(value, typed = false)} ${pick(List("==", "!="))} ${next(value)})",
                  () => s"($a ${pick(List("<", "<=", "==", "!="))} $b)",
                  () => s"(${next("bool")} ${pick(List("and", "or"))} not ${next("bool")})",
                  () => s"(${next("Color", typed = false)} in {Red})"
                )
              case "string" =>
                List(
                  () => s"f\"{(${next("int", typed = false)})} {(${next("double", typed = false)})}\"",
                  () => s"(${next("string", typed = false)} + ${next("string")})"
                )
              case t if structs.contains(t) =>
                val (field, fieldType) = pick(structs(t))
                List(() => s"{${next(t, typed = false)} with $field: ${next(fieldType)}}")
              case t if t.startsWith("list<") =>
                val item = element(t)
                val keep = expr("bool", scope + ("x" -> item), depth - 1, known = true)
                val (a, b) = two(t)
                List(
                  () => s"($a + $b)",
                  () =>
                    s"${next(t, typed = false)}.filter(x => $keep).take(2)",
                  () => s"list<int>[1, 2].map(x => ${expr(item, scope + ("x" -> "int"), depth - 1, known = known)})"
                )
              case _ => Nil
            )
        val text = pick(composed)()
        text

    /** Generic flows that can give this type, with the type for `T`. */
    private def generic(tpe: String): List[(String, String)] =
      val result = if numbers.contains(tpe) then "T" else if tpe.startsWith("list<") then "list<T>" else tpe
      val argument = result match
        case "T"       => Some(tpe)
        case "list<T>" => Some(element(tpe)).filter(numbers.contains)
        case _         => Some(pick(numbers))
      val names = (0 until genericCount).filter(i => genericResults(i % genericResults.size) == result).map(i => s"g$i")
      if names.isEmpty then Nil else argument.map(pick(names) -> _).toList

    /** Statements at an indentation of two spaces, and the names that they leave in scope. */
    def statements(scope: Map[String, String], count: Int): (List[String], Map[String, String]) =
      (1 to count).foldLeft((List.empty[String], scope)) { case ((lines, names), _) =>
        val (name, tpe) = (fresh(), pick(types))
        val value = expr(tpe, names, 3, known = true)
        random.nextInt(6) match
          case 0 => (lines :+ s"  $name = ${expr(tpe, names, 3, known = false)}") -> (names + (name -> tpe))
          case 1 =>
            val step = s"$name := ${expr(tpe, names + (name -> tpe) + ("i" -> "long"), 2, known = true)}"
            val low = expr("long", names, 1, known = false)
            val loop = List(
              s"  var $name: $tpe = $value",
              s"  for i in $low..5:",
              s"    if ${expr("bool", names, 1, known = true)}:",
              s"      $step"
            )
            (lines ++ loop) -> (names + (name -> tpe))
          case 2 =>
            val patterns = List(
              s"  $name: $tpe =",
              s"    ${expr("long", names, 1, known = false)} match",
              s"      case 1: $value",
              s"      default: ${expr(tpe, names, 2, known = true)}"
            )
            (lines ++ patterns) -> (names + (name -> tpe))
          case 3 =>
            val inner = names + ("i" -> "long") + ("held" -> tpe)
            val body = List(
              s"  $name =",
              s"    loop (i: long = 0, held: $tpe = $value):",
              s"      if i > 3 then yield held else recur(i + 1, ${expr(tpe, inner, 2, known = true)})"
            )
            (lines ++ body) -> (names + (name -> tpe))
          case _ => (lines :+ s"  $name: $tpe = $value") -> (names + (name -> tpe))
      }

  private val inputs = Map("n" -> "Nested", "big" -> "long", "xs" -> "list<int>")

  private def source(random: Random): String =
    val outputs = List.tabulate(flowCount)(i => s"f$i" -> types(i % types.size))
    val flows = outputs.zipWithIndex.map { case ((name, output), i) =>
      // Flows call later flows, so declaration order can't matter.
      val later = outputs.drop(i + 1).take(20).groupMap(_._2)(_._1)
      val writer = Writer(random, later)
      val (body, scope) = writer.statements(inputs, 4)
      s"flow $name(n: Nested, big: long, xs: list<int>) -> out: $output\n${body.mkString("\n")}\n" +
        s"  out = ${writer.expr(output, scope, 3, known = true)}\n"
    }
    val tests = List.tabulate(30) { i =>
      val writer = Writer(random, Map.empty)
      val (body, scope) = writer.statements(Map.empty, 3)
      val checks = scope.keys.toList.sorted.map(name => s"  expect $name == $name")
      s"  test literals $i\n${(body ++ checks).map("  " + _).mkString("\n")}\n"
    }
    val makers = types.map { tpe =>
      val value = tpe match
        case t if structs.contains(t)   => structs(t).map((name, t) => s"$name: ${maker(t)}()").mkString("{", ", ", "}")
        case "[long: 3]"                => "[1, 2, 3]"
        case "[Color: 2]"               => "[Color.Red, Color.Green]"
        case t if t.startsWith("list<") => "[]"
        case "bool"                     => "true"
        case "string"                   => "\"\""
        case "Color"                    => "Color.Red"
        case _                          => "1"
      s"flow ${maker(tpe)}() -> out: $tpe\n  out = $value\n"
    }
    declarations + genericFlows(random).mkString("\n") + "\n" + makers.mkString("\n") + "\n" + flows.mkString("\n") +
      "\nflow keep(x: int) -> out: int\n  out = x\n\n" + tests.mkString("\n")

  private def compile(p: ProgramDef): GoToolchain.CompileResult =
    val flows = p.orderedFlows.map(f => f.name -> f).toMap
    val rendered = p.orderedFlows.map { f =>
      s"${f.name}_flow.go" ->
        StructuredFlowGoGenerator.renderFlow(f, Map.empty, Map.empty, flows, p.structs, checkIndexes = true)
    }
    val tests = p.flows.find(_.name == "keep").get.tests
    val harness = TestHarnessGenerator
      .renderCallableTests("keep", tests, Map.empty, Map.empty, Map.empty, flows, p.structs, reportFailures = true)
    val shared = List(
      "types.go" -> GoSourceTemplateEngine.renderTypesFile(p.structs, p.enums),
      "failure.go" -> GoRuntimeLibrary.failures,
      "sort.go" -> GoRuntimeLibrary.sorting(),
      "harness.go" -> harness
    )
    GoToolchain.compileAndRun(shared ++ rendered, GoToolchain.DefaultGoPath)

  test("programs that pass the type checker compile"):
    val text = source(Random(seed))
    val program = unwrap(Parser.parseProgramDef(text))
    val result = compile(program)
    assert(result.success, s"${result.stdout.take(1500)}\n${result.stderr.take(3000)}")
