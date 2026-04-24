package testsupport

import lang.{DiagnosticRenderer, DiagnosticReport, Result}

object TestSupport:
  def unwrap[A](result: Result[A]): A =
    result match
      case Right(value) => value
      case Left(report) =>
        throw RuntimeException(render(report))

  def expectFailure[A](result: Result[A]): DiagnosticReport =
    result match
      case Left(report) => report
      case Right(_)     => throw RuntimeException("Expected failure result")

  def render(report: DiagnosticReport): String =
    DiagnosticRenderer.render(report)
