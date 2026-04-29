package lang

object CompilerIntrinsics:
  val ToJson: String = "toJson"

  def isIntrinsic(name: String): Boolean =
    name == ToJson
