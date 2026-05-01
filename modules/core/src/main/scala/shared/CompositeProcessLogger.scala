package shared

import scala.sys.process.ProcessLogger

case class CompositeProcessLogger(
    stdout: StringBuilder,
    stderr: StringBuilder,
    logger: ProcessLogger
)

object CompositeProcessLogger:
  def apply(): CompositeProcessLogger =
    val stdout = new StringBuilder
    val stderr = new StringBuilder
    val logger = ProcessLogger(out => stdout.append(out).append("\n"), err => stderr.append(err).append("\n"))

    CompositeProcessLogger(stdout, stderr, logger)
