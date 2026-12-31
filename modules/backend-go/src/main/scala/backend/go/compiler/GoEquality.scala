package lang.compiler

import _root_.backend.go.FormosaGoTypeMapping.{fieldName, mapType}
import lang.model.FormosaType
import lang.model.flow.Flow.StructDef

/** Renders `==` on values of any Formosa type.
  *
  * Go compares structs and arrays itself unless they hold a slice. The rest is compared item by item, in a function
  * that evaluates each side once.
  */
object GoEquality:
  def render(left: String, right: String, tpe: FormosaType, structs: Map[String, StructDef]): String =
    def both(body: String): String = s"func(a, b ${mapType(tpe)}) bool { $body }($left, $right)"
    def items(element: FormosaType): String =
      s"for i := range a { if !${render("a[i]", "b[i]", element, structs)} { return false } }; return true"
    tpe match
      case FormosaType.Bytes                  => s"bytes.Equal($left, $right)"
      case FormosaType.ListOf(element)        => both(s"if len(a) != len(b) { return false }; ${items(element)}")
      case _ if !holdsSlice(tpe, structs)     => s"($left == $right)"
      case FormosaType.Array(element, _)      => both(items(element))
      case FormosaType.Named(name)            =>
        val fields = structs(name).fields.map { field =>
          val go = fieldName(field.name)
          render(s"a.$go", s"b.$go", field.tpe, structs)
        }
        both(s"return ${fields.mkString(" && ")}")
      case other => sys.error(s"Internal error in Go generation: '${other.render}' can't be compared")

  private def holdsSlice(tpe: FormosaType, structs: Map[String, StructDef]): Boolean =
    FormosaType.containsList(tpe, structs) || FormosaType.containsBytes(tpe, structs)
