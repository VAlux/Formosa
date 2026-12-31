package lang.types

import lang.SourceRef
import lang.model.FormosaType
import lang.model.flow.FlowExpr
import lang.model.flow.FlowExpr.*

/** Name of the callee in a call to a function input, such as `wanted(x)`. It differs from every declared name, so that
  * effects and call order don't confuse the input with a flow.
  */
object FunctionCall:
  private val suffix = "(...)"

  def apply(input: String): String = input + suffix

  def unapply(callee: String): Option[String] =
    Option.when(callee.endsWith(suffix))(callee.dropRight(suffix.length))

/** Where an expression was written, for making a copy of it elsewhere.
  *
  * @param types
  *   types of the parameters of its flow
  * @param functions
  *   what the function inputs of its flow stand for
  * @param names
  *   new names of the values that it uses
  */
private[types] final case class Origin(
    types: Map[String, FormosaType] = Map.empty,
    functions: Map[String, FunctionValue] = Map.empty,
    names: Map[String, String] = Map.empty
)

/** A checked function such as `x => x > limit`, together with the values around it. */
private[types] final case class FunctionValue(lambda: Lambda, origin: Origin):
  private val used = FunctionValue.free(lambda, Set.empty)

  /** Values from outside the function, with their types as written there. Each one has its current name. */
  def captured: List[(String, FormosaType)] =
    val own = used.collect {
      case value: Var if !origin.functions.contains(value.name) =>
        val written = value.info.tpe.getOrElse(sys.error(s"Internal error: '${value.name}' has no type"))
        origin.names.getOrElse(value.name, value.name) -> FormosaType.substitute(written, origin.types)
    }
    (own ++ passed.flatMap(origin.functions(_).captured)).distinctBy(_._1)

  /** Function inputs of the surrounding flow that this function uses. */
  private def passed: List[String] = used.map(_.name).filter(origin.functions.contains).distinct

  /** The same function in a flow where the captured values have other names. */
  def renamed(names: Map[String, String]): FunctionValue =
    val own = used.map(_.name).filterNot(origin.functions.contains)
    val inner = passed.map(name => name -> origin.functions(name).renamed(names)).toMap
    val next = own.map(name => name -> names(origin.names.getOrElse(name, name))).toMap
    copy(origin = origin.copy(functions = inner, names = next))

private object FunctionValue:
  /** Values that `tree` uses but doesn't define. Only a nested function can define one, because a function is written as
    * a single expression.
    */
  private def free(tree: Any, bound: Set[String]): List[Var] = tree match
    case value: Var           => if bound(value.name) then Nil else List(value)
    case Lambda(params, body) => free(body, bound ++ params)
    case call @ Call(_, FunctionCall(name), args) => Var(name)(using call.info) :: args.flatMap(free(_, bound))
    case _: SourceRef | _: FormosaType => Nil
    case items: Iterable[?]            => items.toList.flatMap(free(_, bound))
    case node: Product                 => node.productIterator.toList.flatMap(free(_, bound))
    case _                             => Nil
