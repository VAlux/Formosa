package lang.impact

import lang.*
import lang.verification.GuaranteeReport
import scala.collection.mutable

final case class Change(
    node: Declaration,
    action: String,
    parts: List[String],
    added: List[String],
    removed: List[String]
)
final case class Finding(node: Declaration, path: List[String], reason: String)
final case class ImpactReport(
    entry: String,
    baseline: String,
    complete: Boolean,
    library: Boolean,
    changes: List[Change] = Nil,
    review: List[Finding] = Nil,
    tests: List[Finding] = Nil,
    proofs: List[Finding] = Nil,
    relink: Option[Boolean] = None,
    verification: Option[GuaranteeReport] = None,
    diagnostics: List[Diagnostic] = Nil
):
  def success: Boolean = complete && diagnostics.isEmpty && verification.forall(_.success)

object ImpactAnalyzer:
  private def changes(old: ProgramSnapshot, now: ProgramSnapshot, valid: Boolean): List[Change] =
    val ids = if valid then old.index.keySet ++ now.index.keySet else old.raw.keySet ++ now.raw.keySet
    ids.toList.sorted.flatMap { id =>
      val before = old.index.get(id)
      val after = now.index.get(id)
      val node = after.orElse(before).get
      val a = before.map(_.parts).getOrElse(Map.empty)
      val b = after.map(_.parts).getOrElse(Map.empty)
      val parts =
        if !valid then Option.when(old.raw.get(id) != now.raw.get(id))("source").toList
        else
          val fields = (a.keySet ++ b.keySet).filter(k => a.get(k) != b.get(k)).toList.sorted
          fields ++ Option.when(before.map(_.kind) != after.map(_.kind))("kind")
      val previous = before.toList.flatMap(_.variants)
      val current = after.toList.flatMap(_.variants)
      val action = if before.isEmpty then "added" else if after.isEmpty then "removed" else "modified"
      Option.when(parts.nonEmpty)(Change(node, action, parts, current.diff(previous), previous.diff(current)))
    }

  /** A deterministic shortest explanation per destination. Include old edges so deleted dependencies still lead to
    * their consumers. Never traverse from a caller into an unaffected sibling.
    */
  private def propagate(
      changes: List[Change],
      nodes: List[Declaration],
      include: String => Boolean
  ): Map[String, List[String]] =
    val consumers = nodes
      .flatMap { d =>
        d.edges.toList.filter((kind, _) => include(kind)).flatMap(_._2).map(_ -> d.id)
      }
      .groupMap(_._1)(_._2)
      .view
      .mapValues(_.distinct.sorted)
      .toMap
    val paths = mutable.Map.empty[String, List[String]]
    val queue = mutable.Queue.from(changes.map(c => List(c.node.id)))
    while queue.nonEmpty do
      val path = queue.dequeue()
      val id = path.last
      if !paths.contains(id) then
        paths(id) = path
        consumers.getOrElse(id, Nil).foreach(next => queue.enqueue(path :+ next))
    paths.toMap

  def compare(
      baseline: String,
      old: ProgramSnapshot,
      current: ProgramDependencies
  ): ImpactReport =
    val now = current.snapshot
    val valid = current.program.isRight
    val library = if valid then now.library else old.library
    val delta = changes(old, now, valid)
    val nodes = old.declarations ++ now.declarations
    val index = if valid then now.index else now.index ++ old.index
    val reviewPaths = propagate(delta, nodes, _ => true)
    val proofOnly = Set("contract", "proof", "verifier")
    val runtime = delta.filter(c => c.node.kind != "test" && c.parts.exists(p => !proofOnly(p)))
    val runtimePaths = propagate(runtime, nodes, k => k != "contract")
    val proofPaths = propagate(delta.filterNot(_.node.kind == "test"), nodes, k => k != "owner")
    val reasons = delta.map(c => c.node.id -> s"${c.action} ${c.parts.mkString(", ")}").toMap
    def findings(paths: Map[String, List[String]]) =
      paths.toList.sortBy(_._1).flatMap { (id, path) =>
        index.get(id).map(d => Finding(d, path, reasons(path.head)))
      }
    val review = findings(reviewPaths).filter(f => f.path.size > 1 && f.node.kind != "test")
    val tests = findings(reviewPaths).filter(_.node.kind == "test")
    def combinations(snapshot: ProgramSnapshot, inputs: List[String]): Option[BigInt] =
      val sizes = inputs.flatMap(id => snapshot.index.get(id).map(_.variants.size))
      Option.when(inputs.nonEmpty && sizes.size == inputs.size && !sizes.contains(0))(sizes.map(BigInt(_)).product)
    val proofs = findings(proofPaths).filter(f => f.node.contracted && (library || f.node.reachable)).map { f =>
      val domain = for
        previous <- old.index.get(f.node.id)
        from <- combinations(old, previous.enumInputs)
        to <- combinations(now, f.node.enumInputs)
        if from != to
      yield s"input domain changed from $from to $to combinations"
      f.copy(reason = domain.getOrElse(f.reason))
    }
    val relink = Option.when(valid && !library)(nodes.exists(d => d.reachable && runtimePaths.contains(d.id)))
    ImpactReport(
      now.entry,
      baseline,
      valid,
      library,
      delta,
      review,
      tests,
      proofs,
      relink,
      diagnostics = current.program.left.toOption.toList.flatMap(_.diagnostics)
    )
