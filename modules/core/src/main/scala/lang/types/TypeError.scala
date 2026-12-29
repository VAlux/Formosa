package lang.types

import lang.SourceRef
import lang.model.FormosaType
import lang.model.FormosaType.*

final case class TypeError(message: String, source: Option[SourceRef])

object TypeError:
  def numeric(tpe: FormosaType): Boolean = tpe == Int32 || tpe == Int64 || tpe == Float32 || tpe == Float64

  /** Advice for a value of type `from` where `to` is needed. Starts a new sentence, or is empty. */
  def hint(from: FormosaType, to: FormosaType): String =
    if Set(from, to) == Set(Int32, Int64) then ". Convert with intToLong or longToInt"
    else if to == FormosaType.String && numeric(from) then ". Put a number into text with f\"{value}\""
    else if from == Html && to == FormosaType.String then ". Read the markup with htmlText"
    else if from == FormosaType.String && to == Html then
      ". Put text into an asset template, or mark finished markup with trustedHtml"
    else if from == ListOf(to) || to == ListOf(from) then ". Put a single item in brackets to join it to a list"
    else
      (from, to) match
        case (Array(element, _), _: ListOf) => fixedSize(element)
        case (_: ListOf, Array(element, _)) => fixedSize(element)
        case _                              => ""

  def fixedSize(element: FormosaType): String =
    s". An array has a fixed size. Write ${ListOf(element).render}[...] for a list"
