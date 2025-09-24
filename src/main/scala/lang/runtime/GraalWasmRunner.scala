package lang.runtime

import org.graalvm.polyglot.io.ByteSequence
import org.graalvm.polyglot.{Context, Source, Value}

object GraalWasmRunner:
  def run(bytes: Array[Byte], args: Any*): Value =
    val context = Context
      .newBuilder("wasm")
      // for old behavior (eval returns module), uncomment:
      // .option("wasm.EvalReturnsInstance", "false")
      .build()
    try
      val value: Value = context.eval(Source.newBuilder("wasm", ByteSequence.create(bytes), "module").build())
      val instance: Value = if value.canInstantiate then value.newInstance() else value
      val exports: Value = instance.getMember("exports")
      val run: Value =
        if (exports != null && exports.hasMember("run")) exports.getMember("run")
        else if (instance.hasMember("run")) instance.getMember("run") // some builds expose exports as top-level members
        else
          val keys = if (exports != null) exports.getMemberKeys else instance.getMemberKeys
          throw new IllegalStateException(s"`run` not exported. Available: $keys")

      run.execute(args*)
    finally context.close()

  def jsonToValue(tpe: String, value: ujson.Value): Any =
    value match
      case ujson.Arr(values) => values.map(elem => jsonToValue(tpe, elem)).toArray
      case ujson.Str(_)      => value.str
      case ujson.Obj(_)      => throw new IllegalArgumentException("Unsupported type: Obj")
      case ujson.Num(number) =>
        tpe match
          case "i32" => number.toInt
          case "i64" => number.toLong
          case "f32" => number.toFloat
          case "f64" => number
          case other => throw new IllegalArgumentException(s"Unsupported wasm type: $other")
      case ujson.False => false
      case ujson.True  => true
      case ujson.Null  => null

  def valueToJson(tpe: String, value: Value): ujson.Value =
    value match
      case arr if arr.hasArrayElements =>
        ujson.Arr((0 until arr.getArraySize.toInt).map(i => valueToJson(tpe, arr.getArrayElement(i)))*)
      case _ =>
        tpe match
          case "bool" => ujson.Bool(value.asBoolean())
          case "str"  => ujson.Str(value.asString())
          case "i32"  => ujson.Num(value.asInt())
          case "i64"  => ujson.Num(value.asLong())
          case "f32"  => ujson.Num(value.asFloat())
          case "f64"  => ujson.Num(value.asDouble())
          case other  => throw new IllegalArgumentException(s"Unsupported return type: $other")
