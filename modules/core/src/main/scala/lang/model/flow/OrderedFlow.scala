package lang.model.flow

import lang.*
import lang.model.flow.Flow.{OrderedBinding, OrderedRegion}
import lang.model.{FormosaType, OrderedAtom, OrderedBlock, OrderedStmt, OrderedValue, Port}
import shared.Show

import scala.annotation.tailrec

/** Ordered ANF-style flow IR used as the semantic/codegen boundary.
  *
  * This representation is the primary compiler input for structured Go generation. It makes evaluation order explicit,
  * keeps only atoms in nested positions, and retains structured `if`/`loop` regions directly.
  */
final case class OrderedFlow(
    name: String,
    inputs: List[Port],
    output: Port,
    statements: List[OrderedStmt]
)

object OrderedFlow:
  /** Returns all callees referenced anywhere in the ordered flow body. */
  def getCalleeNames(flow: OrderedFlow): Set[String] =
    def atomCallees(atom: OrderedAtom): Set[String] = atom match
      case OrderedAtom.Var(_) | OrderedAtom.Literal(_) => Set.empty
      case OrderedAtom.Equal(left, right)              => atomCallees(left) ++ atomCallees(right)
      case OrderedAtom.Binary(_, left, right)          => atomCallees(left) ++ atomCallees(right)
      case OrderedAtom.Negate(arg)                     => atomCallees(arg)
      case OrderedAtom.Text(arg)                       => atomCallees(arg)
      case OrderedAtom.Struct(fields, _)               => fields.flatMap { case (_, value) => atomCallees(value) }.toSet
      case OrderedAtom.Field(target, _)                => atomCallees(target)
      case OrderedAtom.Array(items, _)                 => items.flatMap(atomCallees).toSet
      case OrderedAtom.Index(target, index, _)         => atomCallees(target) ++ atomCallees(index)
      case OrderedAtom.Part(target, count, _)          => atomCallees(target) ++ atomCallees(count)
      case OrderedAtom.Sorted(target, keys)            => atomCallees(target) ++ atomCallees(keys)

    @tailrec
    def valueCallees(value: OrderedValue): Set[String] = value match
      case OrderedValue.Atom(atom)            => atomCallees(atom)
      case OrderedValue.Call(_, callee, args) =>
        Set(callee) ++ args.flatMap(atomCallees).toSet
      case OrderedValue.Yield(value)          => valueCallees(value)
      case OrderedValue.Recur(args)           => args.flatMap(atomCallees).toSet
      case OrderedValue.Condition(cond, thenBranch, elseBranch, _) =>
        atomCallees(cond) ++ regionCallees(thenBranch) ++ regionCallees(elseBranch)
      case OrderedValue.Loop(bindings, body) =>
        bindings.flatMap(b => atomCallees(b.initialValue)).toSet ++ regionCallees(body)

    def stmtCallees(stmt: OrderedStmt): Set[String] = stmt match
      case OrderedStmt.Let(OrderedBinding(_, value)) => valueCallees(value)
      case OrderedStmt.Discard(value)                => valueCallees(value)
      case OrderedStmt.Branch(_, cond, yes, no)      => atomCallees(cond) ++ blockCallees(yes) ++ blockCallees(no)
      case OrderedStmt.Repeat(bindings, test, cond, body) =>
        bindings.flatMap(b => atomCallees(b.initialValue)).toSet ++ test.flatMap(stmtCallees) ++ atomCallees(cond) ++
          blockCallees(body)

    def blockCallees(block: OrderedBlock): Set[String] =
      (block.statements.flatMap(stmtCallees) ++ block.values.flatMap(atomCallees)).toSet

    def regionCallees(region: OrderedRegion): Set[String] =
      region.statements.flatMap(stmtCallees).toSet ++ valueCallees(region.result)

    flow.statements.flatMap(stmtCallees).toSet

  private def renderLiteral(literal: FlowLiteral): String = literal match
    case FlowLiteral.Int32(value)   => value.toString
    case FlowLiteral.Int64(value)   => value.toString
    case FlowLiteral.Float32(value) => value.toString
    case FlowLiteral.Float64(value) => value.toString
    case FlowLiteral.Str(value)     => s""""$value""""
    case FlowLiteral.Bool(value)    => value.toString
    case FlowLiteral.Variant(domain, name) => s"${domain.id}.$name"
    case FlowLiteral.Pattern(name, _, _)      => name
    case FlowLiteral.Unit           => "unit"

  private def renderAtom(atom: OrderedAtom): String = atom match
    case OrderedAtom.Var(name)      => name
    case OrderedAtom.Literal(value) => renderLiteral(value)
    case OrderedAtom.Equal(left, right) =>
      s"${renderAtom(left)} == ${renderAtom(right)}"
    case OrderedAtom.Binary(op, left, right) =>
      s"(${renderAtom(left)} ${op.token} ${renderAtom(right)})"
    case OrderedAtom.Negate(arg) => s"(-${renderAtom(arg)})"
    case OrderedAtom.Text(arg)   => s"text(${renderAtom(arg)})"
    case OrderedAtom.Struct(fields, _) =>
      fields.map { case (name, value) => s"$name = ${renderAtom(value)}" }.mkString("{ ", ", ", " }")
    case OrderedAtom.Field(target, name) =>
      s"${renderAtom(target)}.$name"
    case OrderedAtom.Array(items, tpe) =>
      val open = tpe match
        case list: FormosaType.ListOf => s"${list.render}["
        case _                        => "["
      items.map(renderAtom).mkString(open, ", ", "]")
    case OrderedAtom.Part(target, count, keep) =>
      s"${renderAtom(target)}.${if keep then "take" else "drop"}(${renderAtom(count)})"
    case OrderedAtom.Sorted(target, keys) => s"${renderAtom(target)}.sortBy(${renderAtom(keys)})"
    case OrderedAtom.Index(target, index, _) =>
      s"${renderAtom(target)}[${renderAtom(index)}]"

  private def renderValue(value: OrderedValue): String = value match
    case OrderedValue.Atom(atom) => renderAtom(atom)
    case OrderedValue.Call(callId, callee, args) =>
      s"$callee(${args.map(renderAtom).mkString(", ")}) @${callId.value}"
    case OrderedValue.Yield(value) =>
      s"yield ${renderValue(value)}"
    case OrderedValue.Recur(args) =>
      s"recur(${args.map(renderAtom).mkString(", ")})"
    case OrderedValue.Condition(cond, thenBranch, elseBranch, _) =>
      s"if ${renderAtom(cond)} then ${renderRegion(thenBranch)} else ${renderRegion(elseBranch)}"
    case OrderedValue.Loop(bindings, body) =>
      val renderedBindings = bindings.map(b => s"${b.name} = ${renderAtom(b.initialValue)}").mkString(", ")
      s"loop ($renderedBindings):\n${renderRegionBody(body)}"

  private def renderRegion(region: OrderedRegion): String =
    (List("do:") ++ renderRegionLines(region)).mkString("\n")

  private def renderRegionBody(region: OrderedRegion): String =
    renderRegionLines(region).mkString("\n")

  private def renderRegionLines(region: OrderedRegion): List[String] =
    region.statements.map(renderStmt(_, "    ")) ++ List(s"    yield ${renderValue(region.result)}")

  private def renderStmt(stmt: OrderedStmt, indent: String): String = stmt match
    case OrderedStmt.Let(OrderedBinding(name, value)) => s"$indent$name = ${renderValue(value)}"
    case OrderedStmt.Discard(value)                   => s"${indent}_ = ${renderValue(value)}"
    case OrderedStmt.Branch(names, cond, yes, no) =>
      s"${indent}if ${renderAtom(cond)}:${renderBlock(names, yes, indent)}\n${indent}else:${renderBlock(names, no, indent)}"
    case OrderedStmt.Repeat(bindings, test, cond, body) =>
      val start = bindings.map(b => s"$indent${b.name} = ${renderAtom(b.initialValue)}\n").mkString
      val check = test.map(renderStmt(_, indent + "  ") + "\n").mkString
      s"$start${indent}repeat:\n$check$indent  while ${renderAtom(cond)}:${renderBlock(bindings.map(_.name), body, indent + "  ")}"

  private def renderBlock(names: List[String], block: OrderedBlock, indent: String): String =
    val values = names.zip(block.values).map((name, value) => s"$indent  $name := ${renderAtom(value)}")
    (block.statements.map(renderStmt(_, indent + "  ")) ++ values).map("\n" + _).mkString

  given Show[OrderedFlow] with
    extension (flow: OrderedFlow)
      override def show(): String =
        val body = flow.statements.map(renderStmt(_, "    ")).mkString("\n")
        s"""OrderedFlow(
           |  name=${flow.name},
           |  inputs=${flow.inputs},
           |  output=${flow.output},
           |  body=
           |$body
           |)""".stripMargin
