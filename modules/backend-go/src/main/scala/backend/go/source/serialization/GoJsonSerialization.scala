package backend.go.source.serialization

import _root_.backend.go.FormosaGoTypeMapping.*
import _root_.backend.go.source.{GoSourceTemplateEngine, ResourceLoader}
import _root_.lang.model.FormosaType
import _root_.lang.model.flow.Flow.StructDef
import lang.model.GeneratedCallableDef.{DerivedDecoder, DerivedEncoder}

import scala.collection.mutable

object GoJsonSerialization:
  def renderJsonEncoder(encoder: DerivedEncoder, structs: List[StructDef]): String =
    val value = copyLists("in_value", FormosaType.Named(encoder.targetType), structs.map(s => s.name -> s).toMap)
    GoSourceTemplateEngine.renderGoFile(
      List("encoding/json"),
      ResourceLoader.renderTemplate(
        "json_encoder.go.tmpl",
        Map("name" -> sanitizeName(encoder.name), "targetType" -> sanitizeTypeName(encoder.targetType), "value" -> value)
      )
    )

  def renderJsonDecoder(decoder: DerivedDecoder, structs: List[StructDef]): String =
    val fnName = sanitizeName(decoder.name)
    val targetType = sanitizeTypeName(decoder.targetType)
    val resultType = sanitizeTypeName(decoder.resultType)
    val validatorPrefix = s"__fm_${sanitizeName(decoder.name)}"
    val structMap = structs.map(struct => struct.name -> struct).toMap
    val validatorName = validationFunctionName(validatorPrefix, FormosaType.Named(decoder.targetType))
    val validators = renderValidators(validatorPrefix, FormosaType.Named(decoder.targetType), structMap)
    GoSourceTemplateEngine.renderGoFile(
      List("encoding/json", "fmt"),
      ResourceLoader.renderTemplate(
        "json_decoder.go.tmpl",
        Map(
          "name" -> fnName,
          "resultType" -> resultType,
          "validatorName" -> validatorName,
          "okField" -> fieldName("ok"),
          "errorField" -> fieldName("error"),
          "targetType" -> targetType,
          "valueField" -> fieldName("value"),
          "validators" -> validators
        )
      )
    )

  private def renderValidators(
      prefix: String,
      rootType: FormosaType,
      structMap: Map[String, StructDef]
  ): String =
    val rendered = mutable.LinkedHashMap.empty[String, String]

    def emit(tpe: FormosaType): String =
      val fnName = validationFunctionName(prefix, tpe)
      if !rendered.contains(fnName) then
        val body = tpe match
          case FormosaType.Named(name) if structMap.contains(name) =>
            val checks = structMap(name).fields
              .flatMap { field =>
                val fieldValidator = emit(field.tpe)
                List(
                  s"raw_${sanitizeName(field.name)}, ok := obj[${quoteGoString(field.name)}]",
                  s"""if !ok { return fmt.Errorf("missing field '${field.name}'") }""",
                  s"""if err := $fieldValidator(raw_${sanitizeName(
                      field.name
                    )}); err != nil { return fmt.Errorf("field '${field.name}': %w", err) }"""
                )
              }
              .mkString("\n  ")
            ResourceLoader.renderTemplate(
              "json_validator_struct.go.tmpl",
              Map("name" -> fnName, "checks" -> checks)
            )
          case FormosaType.Array(elementType, size) =>
            ResourceLoader.renderTemplate(
              "json_validator_array.go.tmpl",
              Map("name" -> fnName, "size" -> size.toString, "elementValidator" -> emit(elementType))
            )
          case FormosaType.ListOf(elementType) =>
            ResourceLoader.renderTemplate(
              "json_validator_list.go.tmpl",
              Map("name" -> fnName, "elementValidator" -> emit(elementType))
            )
          case FormosaType.Unit =>
            sys.error("JSON serialization does not support unit")
          case other =>
            ResourceLoader.renderTemplate(
              "json_validator_scalar.go.tmpl",
              Map("name" -> fnName, "goType" -> _root_.backend.go.FormosaGoTypeMapping.mapType(other))
            )
        rendered += fnName -> body
      fnName

    emit(rootType)
    rendered.values.mkString("\n\n")

  private def validationFunctionName(prefix: String, tpe: FormosaType): String =
    s"${prefix}_validate_${sanitizeTypeToken(tpe)}"
