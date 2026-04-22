package lang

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
    block.effectivePromptTemplate.parts
      .map {
        case PromptPart.Text(value) => value
        case PromptPart.Interpolation(path) =>
          val resolvedType = resolvePathType(path, inputTypes, structMap, Some(block.name))
          renderValue(resolvedType, path.render, structMap)
      }
      .mkString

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
      val structDef = structMap.getOrElse(structName, sys.error(s"Unknown struct '$structName' in prompt interpolation"))
      structDef.fields
        .map(field => s""""${field.name}": ${renderValue(field.tpe, s"$path.${field.name}", structMap)}""")
        .mkString("{", ", ", "}")
    case FormosaType.Array(elementType, size) =>
      s"""{"size": $size, "items": [${renderValue(elementType, s"$path[*]", structMap)}]}"""
    case scalar =>
      s"<$path:${scalar.render}>"
