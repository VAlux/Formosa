package lang

import lang.model.flow.Flow.{CallableTest, FlowBinding, StructDef}
import lang.model.flow.{FlowExpr, FlowLiteral, FlowStmt}
import lang.model.test.{TestAssertion, TestStmt}
import lang.model.{BlockDef, FormosaType}

import scala.collection.mutable

enum InterpPathSegment derives CanEqual:
  case Field(name: String)
  case Index(value: Int)

enum PromptPart derives CanEqual:
  case Text(value: String)
  case Interpolation(path: InterpPath)

final case class InterpPath(rootInput: String, segments: List[InterpPathSegment] = Nil) derives CanEqual:
  def render: String =
    segments.foldLeft(rootInput) {
      case (acc, InterpPathSegment.Field(name))  => s"$acc.$name"
      case (acc, InterpPathSegment.Index(value)) => s"$acc[$value]"
    }

  def canonical: String = render

object PromptInterpolation:
  def validateBlock(block: BlockDef, structs: List[StructDef] = Nil): Unit =
    val inputTypes = block.inputs.map(port => port.name -> port.tpe).toMap
    val structMap = structs.map(struct => struct.name -> struct).toMap
    block.effectivePromptTemplate.parts.foreach {
      case PromptPart.Text(_) => ()
      case PromptPart.Interpolation(path) =>
        resolvePathType(path, inputTypes, structMap, Some(block.name))
        ()
    }

  def renderBlockDescription(block: BlockDef, structs: List[StructDef] = Nil): String =
    val inputTypes = block.inputs.map(port => port.name -> port.tpe).toMap
    val structMap = structs.map(struct => struct.name -> struct).toMap
    val exampleInputs = findExampleInputs(block)
    block.effectivePromptTemplate.parts.map {
      case PromptPart.Text(value) => value
      case PromptPart.Interpolation(path) =>
        val resolvedType = resolvePathType(path, inputTypes, structMap, Some(block.name))
        exampleInputs
          .get(path.rootInput)
          .flatMap(resolveConcretePath(_, path.segments))
          .map(renderConcreteValue(_, resolvedType, structMap))
          .getOrElse(renderValue(resolvedType, path.render, structMap))
    }.mkString

  private def resolvePathType(
      path: InterpPath,
      inputTypes: Map[String, FormosaType],
      structMap: Map[String, StructDef],
      blockName: Option[String]
  ): FormosaType =
    def fail(message: String): Nothing =
      blockName match
        case Some(name) => sys.error(s"Block '$name' prompt interpolation '${path.render}' $message")
        case None       => sys.error(s"Prompt interpolation '${path.render}' $message")

    val initial =
      inputTypes.getOrElse(path.rootInput, fail(s"references unknown input '${path.rootInput}'"))

    path.segments.foldLeft(initial) {
      case (FormosaType.Named(structName), InterpPathSegment.Field(fieldName)) =>
        structMap
          .get(structName)
          .flatMap(_.fields.find(_.name == fieldName).map(_.tpe))
          .getOrElse(fail(s"references unknown field '$fieldName' on struct '$structName'"))
      case (other, InterpPathSegment.Field(fieldName)) =>
        fail(s"cannot access field '$fieldName' on non-struct type '${other.render}'")
      case (FormosaType.Array(elementType, size), InterpPathSegment.Index(index)) =>
        if index < 0 || index >= size then fail(s"uses index $index outside array bounds 0..${size - 1}")
        elementType
      case (other, InterpPathSegment.Index(_)) =>
        fail(s"cannot index into non-array type '${other.render}'")
    }

  private def renderValue(tpe: FormosaType, path: String, structMap: Map[String, StructDef]): String = tpe match
    case FormosaType.Named(structName) =>
      val structDef =
        structMap.getOrElse(structName, sys.error(s"Unknown struct '$structName' in prompt interpolation"))
      structDef.fields
        .map(field => s""""${field.name}": ${renderValue(field.tpe, s"$path.${field.name}", structMap)}""")
        .mkString("{", ", ", "}")
    case FormosaType.Array(elementType, size) =>
      s"""{"size": $size, "items": [${renderValue(elementType, s"$path[*]", structMap)}]}"""
    case FormosaType.ListOf(elementType) =>
      s"[${renderValue(elementType, s"$path[*]", structMap)}, ...]"
    case scalar =>
      s"<$path:${scalar.render}>"

  private def findExampleInputs(block: BlockDef): Map[String, FlowExpr] =
    block.tests.iterator
      .map(extractExampleInputs(block, _))
      .collectFirst { case Some(values) => values }
      .getOrElse(Map.empty)

  private def extractExampleInputs(block: BlockDef, test: CallableTest): Option[Map[String, FlowExpr]] =
    val env = mutable.Map.empty[String, FlowExpr]

    test.statements.iterator.collectFirst(Function.unlift {
      case TestStmt.Flow(FlowStmt.Let(FlowBinding(name, expr, _))) =>
        materializeConcreteExpr(expr, env.toMap).foreach(env.update(name, _))
        None
      case TestStmt.Flow(_) =>
        None
      case TestStmt.Expect(assertion, _) =>
        findInvocationArgs(block.name, assertion)
          .flatMap { args =>
            val resolvedArgs = args.map(materializeConcreteExpr(_, env.toMap))
            Option.when(resolvedArgs.forall(_.nonEmpty)) {
              block.inputs.zip(resolvedArgs.flatten).map { case (port, value) => port.name -> value }.toMap
            }
          }
    })

  private def findInvocationArgs(name: String, assertion: TestAssertion): Option[List[FlowExpr]] = assertion match
    case TestAssertion.Bool(expr)           => findInvocationArgs(name, expr)
    case TestAssertion.Compare(lhs, _, rhs) => findInvocationArgs(name, lhs).orElse(findInvocationArgs(name, rhs))

  private def findInvocationArgs(name: String, expr: FlowExpr): Option[List[FlowExpr]] = expr match
    case FlowExpr.Call(_, callee, args) if callee == name =>
      Some(args)
    case FlowExpr.Call(_, _, args) =>
      args.iterator.map(findInvocationArgs(name, _)).collectFirst { case Some(found) => found }
    case FlowExpr.Field(target, _) =>
      findInvocationArgs(name, target)
    case FlowExpr.StructLiteral(fields) =>
      fields.iterator.map { case (_, value) => findInvocationArgs(name, value) }.collectFirst { case Some(found) =>
        found
      }
    case FlowExpr.StructUpdate(base, fields, _, _) =>
      (base :: fields.map(_._2)).iterator.map(findInvocationArgs(name, _)).collectFirst { case Some(found) => found }
    case FlowExpr.ArrayLiteral(items, _, _) =>
      items.iterator.map(findInvocationArgs(name, _)).collectFirst { case Some(found) => found }
    case FlowExpr.Method(target, _, args, _, _) =>
      (target :: args).iterator.map(findInvocationArgs(name, _)).collectFirst { case Some(found) => found }
    case FlowExpr.Lambda(_, body) =>
      findInvocationArgs(name, body)
    case FlowExpr.Index(target, index, _) =>
      findInvocationArgs(name, target).orElse(findInvocationArgs(name, index))
    case FlowExpr.Binary(_, left, right, _) =>
      findInvocationArgs(name, left).orElse(findInvocationArgs(name, right))
    case FlowExpr.Negate(arg, _) =>
      findInvocationArgs(name, arg)
    case FlowExpr.Format(parts, _, _) =>
      parts.iterator.map(findInvocationArgs(name, _)).collectFirst { case Some(found) => found }
    case FlowExpr.Yield(inner) =>
      findInvocationArgs(name, inner)
    case FlowExpr.Recur(args) =>
      args.iterator.map(findInvocationArgs(name, _)).collectFirst { case Some(found) => found }
    case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
      findInvocationArgs(name, cond)
        .orElse(findInvocationArgs(name, thenBranch))
        .orElse(findInvocationArgs(name, elseBranch))
    case FlowExpr.Match(scrutinee, cases, defaultBranch, _) =>
      findInvocationArgs(name, scrutinee)
        .orElse(cases.iterator.map(arm => findInvocationArgs(name, arm.body)).collectFirst { case Some(found) =>
          found
        })
        .orElse(defaultBranch.flatMap(findInvocationArgs(name, _)))
    case FlowExpr.Do(region) =>
      region.statements.iterator.flatMap(FlowStmt.expressions)
        .map(findInvocationArgs(name, _))
        .collectFirst { case Some(found) => found }
        .orElse(findInvocationArgs(name, region.result))
    case FlowExpr.Loop(bindings, body) =>
      bindings.iterator
        .map(binding => findInvocationArgs(name, binding.initialValue))
        .collectFirst { case Some(found) => found }
        .orElse(
          body.statements.iterator.flatMap(FlowStmt.expressions)
        .map(findInvocationArgs(name, _))
            .collectFirst { case Some(found) => found }
        )
        .orElse(findInvocationArgs(name, body.result))
    case FlowExpr.Var(_) | FlowExpr.Literal(_) =>
      None

  private def materializeConcreteExpr(expr: FlowExpr, env: Map[String, FlowExpr]): Option[FlowExpr] = expr match
    case lit @ FlowExpr.Literal(_) =>
      Some(lit)
    case FlowExpr.Var(name) =>
      env.get(name).flatMap(materializeConcreteExpr(_, env))
    case FlowExpr.StructLiteral(fields) =>
      val resolved = fields.map { case (name, value) => materializeConcreteExpr(value, env).map(name -> _) }
      Option.when(resolved.forall(_.nonEmpty))(FlowExpr.StructLiteral(resolved.flatten))
    case FlowExpr.StructUpdate(base, updates, _, _) =>
      for
        case FlowExpr.StructLiteral(fields) <- materializeConcreteExpr(base, env)
        case FlowExpr.StructLiteral(changed) <- materializeConcreteExpr(FlowExpr.StructLiteral(updates), env)
      yield FlowExpr.StructLiteral(fields.map((name, value) => name -> changed.toMap.getOrElse(name, value)))
    case FlowExpr.ArrayLiteral(items, element, _) =>
      val resolved = items.map(materializeConcreteExpr(_, env))
      Option.when(resolved.forall(_.nonEmpty))(FlowExpr.ArrayLiteral(resolved.flatten, element))
    case FlowExpr.Field(target, fieldName) =>
      materializeConcreteExpr(target, env).flatMap {
        case FlowExpr.StructLiteral(fields) => fields.find(_._1 == fieldName).flatMap { case (_, value) => Some(value) }
        case _                              => None
      }
    case FlowExpr.Index(target, FlowExpr.Literal(FlowLiteral.Int32(index)), _) =>
      materializeConcreteExpr(target, env).flatMap {
        case FlowExpr.ArrayLiteral(items, _, _) => items.lift(index)
        case _                            => None
      }
    case FlowExpr.Index(target, FlowExpr.Literal(FlowLiteral.Int64(index)), _) =>
      materializeConcreteExpr(target, env).flatMap {
        case FlowExpr.ArrayLiteral(items, _, _) => items.lift(index.toInt)
        case _                            => None
      }
    case _ =>
      None

  private def resolveConcretePath(expr: FlowExpr, segments: List[InterpPathSegment]): Option[FlowExpr] =
    segments match
      case Nil => Some(expr)
      case InterpPathSegment.Field(fieldName) :: tail =>
        expr match
          case FlowExpr.StructLiteral(fields) =>
            fields.find(_._1 == fieldName).flatMap { case (_, value) => resolveConcretePath(value, tail) }
          case _ =>
            None
      case InterpPathSegment.Index(index) :: tail =>
        expr match
          case FlowExpr.ArrayLiteral(items, _, _) =>
            items.lift(index).flatMap(resolveConcretePath(_, tail))
          case _ =>
            None

  private def renderConcreteValue(expr: FlowExpr, tpe: FormosaType, structMap: Map[String, StructDef]): String =
    (expr, tpe) match
      case (FlowExpr.Literal(FlowLiteral.Int32(value)), FormosaType.Int32)     => value.toString
      case (FlowExpr.Literal(FlowLiteral.Int64(value)), FormosaType.Int64)     => value.toString
      case (FlowExpr.Literal(FlowLiteral.Float32(value)), FormosaType.Float32) => value.toString
      case (FlowExpr.Literal(FlowLiteral.Float64(value)), FormosaType.Float64) => value.toString
      case (FlowExpr.Literal(FlowLiteral.Str(value)), FormosaType.String)      => s""""${escapePromptString(value)}""""
      case (FlowExpr.Literal(FlowLiteral.Bool(value)), FormosaType.Bool)       => value.toString
      case (FlowExpr.Literal(FlowLiteral.Unit), FormosaType.Unit)              => "unit"
      case (FlowExpr.StructLiteral(fields), FormosaType.Named(structName)) =>
        val structDef =
          structMap.getOrElse(structName, sys.error(s"Unknown struct '$structName' in prompt interpolation"))
        structDef.fields
          .map { field =>
            val value = fields.find(_._1 == field.name).map(_._2).getOrElse(sys.error(s"Missing field '${field.name}'"))
            s""""${field.name}": ${renderConcreteValue(value, field.tpe, structMap)}"""
          }
          .mkString("{", ", ", "}")
      case (FlowExpr.ArrayLiteral(items, _, _), arrayType: FormosaType.Array) =>
        items.map(renderConcreteValue(_, arrayType.elementType, structMap)).mkString("[", ", ", "]")
      case (FlowExpr.ArrayLiteral(items, _, _), FormosaType.ListOf(elementType)) =>
        items.map(renderConcreteValue(_, elementType, structMap)).mkString("[", ", ", "]")
      case _ =>
        renderValue(tpe, "<example>", structMap)

  private def escapePromptString(value: String): String =
    value.replace("\\", "\\\\").replace("\"", "\\\"")
