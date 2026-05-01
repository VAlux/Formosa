package backend.go.source.serialization

import _root_.backend.go.FormosaGoTypeMapping.{fieldName, quoteGoString, sanitizeName, sanitizeTypeName, sanitizeTypeToken}
import _root_.lang.model.flow.Flow.StructDef
import _root_.lang.model.{FormosaType, GeneratedCallableDef}
import _root_.backend.go.source.GoSourceTemplateEngine

import scala.collection.mutable

object GoJsonSerialization:
  def renderJsonEncoder(encoder: GeneratedCallableDef.DerivedEncoder): String =
    val fnName = sanitizeName(encoder.name)
    val targetType = sanitizeTypeName(encoder.targetType)
    GoSourceTemplateEngine.renderGoFile(
      List("encoding/json"),
      s"""|func $fnName(in_value $targetType) string {
          |  __fm_json, err := json.Marshal(in_value)
          |  if err != nil {
          |    return ""
          |  }
          |  return string(__fm_json)
          |}""".stripMargin
    )

  def renderJsonDecoder(decoder: GeneratedCallableDef.DerivedDecoder, structs: List[StructDef]): String =
    val fnName = sanitizeName(decoder.name)
    val targetType = sanitizeTypeName(decoder.targetType)
    val resultType = sanitizeTypeName(decoder.resultType)
    val validatorPrefix = s"__fm_${sanitizeName(decoder.name)}"
    val structMap = structs.map(struct => struct.name -> struct).toMap
    val validatorName = validationFunctionName(validatorPrefix, FormosaType.Named(decoder.targetType))
    val validators = renderValidators(validatorPrefix, FormosaType.Named(decoder.targetType), structMap)
    val okField = fieldName("ok")
    val valueField = fieldName("value")
    val errorField = fieldName("error")
    GoSourceTemplateEngine.renderGoFile(
      List("encoding/json", "fmt"),
      s"""|func $fnName(in_json string) $resultType {
          |  raw := json.RawMessage([]byte(in_json))
          |  if err := $validatorName(raw); err != nil {
          |    return $resultType{$okField: false, $errorField: err.Error()}
          |  }
          |  var value $targetType
          |  if err := json.Unmarshal(raw, &value); err != nil {
          |    return $resultType{$okField: false, $errorField: err.Error()}
          |  }
          |  return $resultType{$okField: true, $valueField: value, $errorField: ""}
          |}
          |
          |$validators""".stripMargin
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
            val struct = structMap(name)
            val checks = struct.fields
              .flatMap { field =>
                val fieldValidator = emit(field.tpe)
                List(
                  s"raw_${sanitizeName(field.name)}, ok := obj[${quoteGoString(field.name)}]",
                  s"""if !ok { return fmt.Errorf("missing field '${field.name}'") }""",
                  s"""if err := $fieldValidator(raw_${sanitizeName(field.name)}); err != nil { return fmt.Errorf("field '${field.name}': %w", err) }"""
                )
              }
              .mkString("\n  ")
            s"""|func $fnName(raw json.RawMessage) error {
                |  var obj map[string]json.RawMessage
                |  if err := json.Unmarshal(raw, &obj); err != nil {
                |    return err
                |  }
                |  $checks
                |  return nil
                |}""".stripMargin
          case FormosaType.Array(elementType, size) =>
            val elementValidator = emit(elementType)
            s"""|func $fnName(raw json.RawMessage) error {
                |  var items []json.RawMessage
                |  if err := json.Unmarshal(raw, &items); err != nil {
                |    return err
                |  }
                |  if len(items) != $size {
                |    return fmt.Errorf("array length mismatch: expected $size, got %d", len(items))
                |  }
                |  for idx, item := range items {
                |    if err := $elementValidator(item); err != nil {
                |      return fmt.Errorf("index %d: %w", idx, err)
                |    }
                |  }
                |  return nil
                |}""".stripMargin
          case FormosaType.Unit =>
            sys.error("JSON serialization does not support unit")
          case other =>
            s"""|func $fnName(raw json.RawMessage) error {
                |  var value ${_root_.backend.go.FormosaGoTypeMapping.mapType(other)}
                |  return json.Unmarshal(raw, &value)
                |}""".stripMargin
        rendered += fnName -> body
      fnName

    emit(rootType)
    rendered.values.mkString("\n\n")

  private def validationFunctionName(prefix: String, tpe: FormosaType): String =
    s"${prefix}_validate_${sanitizeTypeToken(tpe)}"

  def validateJsonType(tpe: FormosaType, structMap: Map[String, StructDef]): Either[String, Unit] =
    tpe match
      case FormosaType.Unit => Left("JSON serialization does not support unit")
      case FormosaType.Named(name) if !structMap.contains(name) =>
        Left(s"JSON serialization references unknown struct '$name'")
      case FormosaType.Named(name) =>
        structMap(name).fields.foldLeft[Either[String, Unit]](Right(())) { case (acc, field) =>
          acc.flatMap(_ => validateJsonType(field.tpe, structMap))
        }
      case FormosaType.Array(elementType, _) => validateJsonType(elementType, structMap)
      case _                                 => Right(())
