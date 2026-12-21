package lang.backend

final case class BackendId(value: String) extends AnyVal:
  override def toString: String = value

final case class GeneratedFile(path: String, content: String)

final case class GeneratedArtifact(
    backendId: BackendId,
    files: List[GeneratedFile],
    primaryPath: String,
    implementation: Option[lang.verification.BlockImplementation] = None
):
  def primaryContent: String =
    files
      .find(_.path == primaryPath)
      .map(_.content)
      .getOrElse(sys.error(s"Generated artifact is missing primary file '$primaryPath'"))

object GeneratedArtifact:
  val GoBackendId: BackendId = BackendId("go")

  def single(backendId: BackendId, path: String, content: String): GeneratedArtifact =
    GeneratedArtifact(backendId, List(GeneratedFile(path, content)), path)

final case class ToolResult(exitCode: Int, stdout: String, stderr: String):
  def success: Boolean = exitCode == 0
