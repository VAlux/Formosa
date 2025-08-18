package lang.runtime

import org.graalvm.polyglot.io.ByteSequence
import org.graalvm.polyglot.{Context, Source, Value}

object GraalWasmRunner:
  def callRun(bytes: Array[Byte], args: Any*): Value = {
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

      run.execute(args*)
    } finally ctx.close()
  }

  def jsonToJvmArg(tpe: String, v: ujson.Value): Object = tpe match
    case "i32" => Integer.valueOf(v.num.toInt)
    case "i64" => java.lang.Long.valueOf(v.num.toLong)
    case "f32" => java.lang.Float.valueOf(v.num.toFloat)
    case "f64" => java.lang.Double.valueOf(v.num)
    case other => throw new IllegalArgumentException(s"Unsupported param type: $other")

  def jvmToJson(tpe: String, v: Value): ujson.Value = tpe match
    case "i32" => ujson.Num(v.asInt())
    case "i64" => ujson.Num(v.asLong())
    case "f32" => ujson.Num(v.asFloat())
    case "f64" => ujson.Num(v.asDouble())
    case other => throw new IllegalArgumentException(s"Unsupported return type: $other")
