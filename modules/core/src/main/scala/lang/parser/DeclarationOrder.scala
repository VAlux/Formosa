package lang.parser

import scala.collection.mutable

/** Orders declarations so that each one comes after the ones it uses.
  *
  * @param cycles
  *   each cycle once, as the path from its first declaration back to it
  */
private[parser] final case class DeclarationOrder(names: List[String], cycles: List[List[String]])

private[parser] object DeclarationOrder:
  def apply(names: List[String], uses: String => Iterable[String]): DeclarationOrder =
    val declared = names.toSet
    val done = mutable.LinkedHashSet.empty[String]
    val cycles = mutable.ListBuffer.empty[List[String]]

    /** `path` holds the open declarations, the innermost first. */
    def visit(name: String, path: List[String]): Unit =
      if path.contains(name) then cycles += (name :: path.takeWhile(_ != name) ::: List(name)).reverse
      else if !done(name) then
        uses(name).filter(declared).foreach(visit(_, name :: path))
        done += name

    names.foreach(visit(_, Nil))
    DeclarationOrder(done.toList, cycles.toList)
