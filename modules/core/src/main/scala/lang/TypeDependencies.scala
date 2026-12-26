package lang

import lang.model.FormosaType
import lang.model.flow.{FlowExpr, FlowLiteral}
import scala.collection.mutable

/** A block can use its ports (including interpolated fields) and literals in its own tests. Literal inference considers
  * every struct with the same field names, even without an expected type.
  */
object TypeDependencies:
  def names(tpe: FormosaType): Set[String] = tpe match
    case FormosaType.Named(name)       => Set(name)
    case FormosaType.Finite(id, _)     => Set(id)
    case FormosaType.Array(element, _) => names(element)
    case FormosaType.ListOf(element)   => names(element)
    case _                             => Set.empty

  /** Visit nested expression regions, match arms, setup statements and both sides of assertions. */
  private[lang] def visit(tree: Any)(consume: PartialFunction[Any, Unit]): Unit =
    consume.lift(tree)
    tree match
      case _: SourceRef | _: FormosaType => ()
      case xs: Iterable[?]               => xs.foreach(visit(_)(consume))
      case p: Product                    => p.productIterator.foreach(visit(_)(consume))
      case _                             => ()

  def literals(tree: Any, structs: List[StructDef]): Set[String] =
    val result = mutable.Set.empty[String]
    visit(tree) {
      case FlowLiteral.Variant(domain, _) => result += domain.id
      case FlowExpr.ArrayLiteral(_, Some(element), _) => result ++= names(element)
      case FlowExpr.StructUpdate(_, _, _, struct) => result ++= struct.fold(structs)(List(_)).map(_.name)
      case FlowExpr.StructLiteral(fields) =>
        val keys = fields.map(_._1).toSet
        val candidates = structs.filter(_.fields.map(_.name).toSet == keys)
        result ++= (if candidates.isEmpty then structs else candidates).map(_.name)
    }
    result.toSet

  def forBlock(block: BlockDef, structs: List[StructDef]): List[StructDef] =
    val byName = structs.map(s => s.name -> s).toMap
    val roots = (block.output :: block.inputs).flatMap(p => names(p.tpe)) ++ literals(block.tests, structs)
    val needed = mutable.Set.empty[String]
    val pending = mutable.Queue.from(roots)
    while pending.nonEmpty do
      val id = pending.dequeue()
      if needed.add(id) then
        byName.get(id) match
          case None    => return structs
          case Some(s) => pending ++= s.fields.flatMap(f => names(f.tpe))
    structs.filter(s => needed(s.name))
