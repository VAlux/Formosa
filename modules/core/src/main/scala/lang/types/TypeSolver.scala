package lang.types

import lang.model.FormosaType
import lang.model.FormosaType.*

import scala.collection.mutable

/** Finds the types that the parameters of one declaration stand for. Types have to match exactly, so each step only
  * compares two trees. The first type found for a parameter stays, and the checker reports values that differ from it.
  */
final class TypeSolver(params: List[String]):
  private val found = mutable.Map.empty[String, FormosaType]

  def solve(declared: FormosaType, actual: FormosaType): Unit = (declared, actual) match
    case (Param(name), tpe) if params.contains(name) => if !found.contains(name) then found(name) = tpe
    case (Array(a, _), Array(b, _))                  => solve(a, b)
    case (ListOf(a), ListOf(b))                      => solve(a, b)
    case (Applied(a, xs), Applied(b, ys)) if a == b  => xs.lazyZip(ys).foreach(solve)
    case (Function(xs, x), Function(ys, y)) =>
      xs.lazyZip(ys).foreach(solve)
      solve(x, y)
    case _ => ()

  /** The type with every solved parameter filled in. */
  def apply(tpe: FormosaType): FormosaType = FormosaType.substitute(tpe, found.toMap)

  def isOpen(tpe: FormosaType): Boolean =
    FormosaType.params(tpe).exists(name => params.contains(name) && !found.contains(name))

  def open: List[String] = params.filterNot(found.contains)

  def get(name: String): Option[FormosaType] = found.get(name)

  /** One type for each parameter. */
  def solution: Option[List[FormosaType]] = Option.when(open.isEmpty)(params.map(found))
