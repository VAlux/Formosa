package lang.parser

/** An error in the body of a flow, with the line that it is about. */
private[parser] final case class FlowTypeError(message: String, source: Option[lang.SourceRef])
    extends RuntimeException(message)
