package lang.types

import lang.TypeDependencies
import lang.model.FormosaType
import lang.model.FormosaType.*
import lang.model.flow.*
import lang.model.flow.FlowExpr.*

import scala.collection.mutable

/** What a flow does with a value, where not every type allows it. */
enum Use derives CanEqual:
  case Operator(op: FlowOperator)
  case Negate, SortKey, Text, WholeNumber

  /** Short form for `formosa parse`. */
  def render: String = this match
    case Operator(op) => op.token
    case Negate       => "-"
    case SortKey      => "sortBy"
    case Text         => "f\"...\""
    case WholeNumber  => "whole numbers"

/** Something that a generic flow needs from its types.
  *
  * @param on
  *   type with at least one parameter
  * @param through
  *   the other generic flow that has the operator, if it isn't in the flow itself
  */
final case class Need(use: Use, on: FormosaType, through: Option[String] = None):
  /** Message for a call that puts `found` in the place of [[on]]. */
  def unmet(callee: String, found: FormosaType): String =
    val by = through.fold("")(name => s" through '$name'")
    use match
      case Use.WholeNumber => s"'$callee' uses a whole number as ${on.render}$by, but ${found.render} can't hold it"
      case _ => s"'$callee' uses '${use.render}' on ${on.render}$by, but ${found.render} doesn't support it"

object Need:
  /** Such as `T: >, ==`. */
  def render(needs: List[Need]): String =
    needs
      .map(_.on.render)
      .distinct
      .map(on => s"$on: ${needs.filter(_.on.render == on).map(_.use.render).distinct.mkString(", ")}")
      .mkString("; ")

/** Finds out what checked generic flows need from their types, and whether each call provides it. */
final class TypeNeeds(table: TypeTable, flows: List[Flow]):
  private val generic = flows.filter(_.params.nonEmpty).map(f => f.name -> f).toMap
  private val found = mutable.Map.empty[String, List[Need]]
  private val errors = mutable.ListBuffer.empty[TypeError]

  /** Needs by the name of the flow, and errors in the order of the source. */
  def check(): (Map[String, List[Need]], List[TypeError]) =
    flows.foreach { flow =>
      errors ++= visit(flow.statements)._2
      flow.tests.foreach { test =>
        errors ++= visit(test)._2.map(e => e.copy(message = s"Test '${test.name}': ${e.message}"))
      }
    }
    (generic.keys.map(name => name -> of(name)).filter(_._2.nonEmpty).toMap, errors.toList)

  private def of(name: String): List[Need] =
    found.getOrElse(
      name, {
        // Flows in a cycle have their own error.
        found(name) = Nil
        val needs = generic.get(name).fold(Nil)(f => visit(f.statements)._1)
        found(name) = needs
        needs
      }
    )

  private def visit(tree: Any): (List[Need], List[TypeError]) =
    val needs = mutable.ListBuffer.empty[Need]
    val problems = mutable.ListBuffer.empty[TypeError]
    def use(value: FlowExpr, how: Use): Unit = value.info.tpe.foreach(need(how, _, None))
    def need(how: Use, on: FormosaType, through: Option[String]): Unit =
      if FormosaType.params(on).nonEmpty then needs += Need(how, on, through)
    TypeDependencies.visit(tree) {
      case Binary(op, left, _, _)                      => use(left, Use.Operator(op))
      case Negate(arg, _)                              => use(arg, Use.Negate)
      case value @ Literal(_: FlowLiteral.Int32)       => use(value, Use.WholeNumber)
      case Method(_, "sortBy", List(Lambda(_, key)), _, _) => use(key, Use.SortKey)
      case Format(parts, _, _)                         => parts.foreach(use(_, Use.Text))
      case call: Call if call.info.types.nonEmpty =>
        val types = generic.get(call.callee).fold(Map.empty)(_.params.zip(call.info.types).toMap)
        val (met, unmet) = of(call.callee)
          .map(n => n -> FormosaType.substitute(n.on, types))
          .partition((n, on) => table.supports(on, n.use))
        met.foreach((n, on) => need(n.use, on, n.through.orElse(Some(call.callee))))
        // The first problem of a type is enough.
        unmet.distinctBy((n, _) => FormosaType.params(n.on)).foreach { (n, on) =>
          problems += TypeError(n.unmet(call.callee, on), call.info.source)
        }
    }
    // A list accepts '+' for every item type.
    val open = needs.toList.filter(n => n.on.isInstanceOf[Param] || n.use != Use.Operator(FlowOperator.Add))
    open.distinctBy(n => (n.use, n.on)) -> problems.toList
