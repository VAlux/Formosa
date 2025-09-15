package lang.runtime

import org.graalvm.polyglot.io.ByteSequence
import org.graalvm.polyglot.{Context, Source, Value}

object GraalWasmRunner:
  def run(bytes: Array[Byte], args: Any*): Value = {
    val ctx = Context
      .newBuilder("wasm")
      // if you prefer old behavior (eval returns module), uncomment:
      // .option("wasm.EvalReturnsInstance", "false")
      .build()
    try {
      val value: Value = ctx.eval(Source.newBuilder("wasm", ByteSequence.create(bytes), "module").build())

      // value is either a module (canInstantiate=true) or already an instance
      val inst: Value = if value.canInstantiate then value.newInstance() else value

      // First try the documented "exports" bag
      val exports = inst.getMember("exports")
      val run =
        if (exports != null && exports.hasMember("run")) exports.getMember("run")
        else if (inst.hasMember("run")) inst.getMember("run") // some builds expose exports as top-level members
        else
          val keys = if (exports != null) exports.getMemberKeys else inst.getMemberKeys
          throw new IllegalStateException(s"`run` not exported. Available: $keys")

      println(s"Running wasm, bytes size: ${bytes.length}, args: $args")
      val res = run.execute(args*)
      println(s"Wasm run completed, result: $res")
      res
    } finally ctx.close()
  }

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
