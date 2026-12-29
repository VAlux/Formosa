package entrypoint

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.Using

private object ReportFixtures:
  val clamp = "examples/verified-clamp.fz"

  def withCache(body: Path => Unit): Unit =
    val root = Files.createTempDirectory("formosa-report-")
    try body(root)
    finally
      val files = Using.resource(Files.walk(root))(_.iterator.asScala.toList)
      files.reverse.foreach(Files.deleteIfExists(_))
