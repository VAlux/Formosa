package lang.model.test

import lang.model.flow.FlowStmt

/** Ordered test statement attached to a block or flow.
  *
  * Tests intentionally allow Flow-style setup statements interleaved with top-level expectations.
  */
sealed trait TestStmt derives CanEqual

object TestStmt:
  final case class Flow(stmt: FlowStmt) extends TestStmt
  final case class Expect(assertion: TestAssertion, source: String) extends TestStmt
