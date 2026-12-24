package lang.impact

import lang.*
import lang.backend.LanguageBackend
import lang.verification.{BlockImplementation, GuaranteeReport}
import versioning.cas.{BlockStorage, ProofContext}
import scala.collection.mutable

final case class Change(
    node: Declaration,
    action: String,
    parts: List[String],
    added: List[String],
    removed: List[String]
)
final case class Finding(node: Declaration, path: List[String], reason: String)
final case class ArtifactDecision(
    name: String,
    changed: Boolean,
    action: String,
    state: String,
    reason: String,
    verifiedAction: Option[String],
    evidence: Option[String],
    evidenceReason: Option[String]
)
final case class ImpactReport(
    entry: String,
    baseline: String,
    complete: Boolean,
    library: Boolean,
    changes: List[Change] = Nil,
    review: List[Finding] = Nil,
    tests: List[Finding] = Nil,
    artifacts: List[ArtifactDecision] = Nil,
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
          fields ++ Option.when(before.map(_.kind) != after.map(_.kind))("kind") ++
            Option.when(before.flatMap(_.generation) != after.flatMap(_.generation))("generation") ++
            Option.when(before.flatMap(_.artifact) != after.flatMap(_.artifact))("artifact") ++
            Option.when(before.flatMap(_.proof) != after.flatMap(_.proof))("proof")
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
      current: ProgramDependencies,
      backend: LanguageBackend,
      storage: BlockStorage,
      context: ProofContext
  ): ImpactReport =
    val now = current.snapshot
    val valid = current.program.isRight
    val library = if valid then now.library else old.library
    val delta = changes(old, now, valid)
    val nodes = old.declarations ++ now.declarations
    val index = if valid then now.index else now.index ++ old.index
    // A digest change derived from another edit should retain the path to that edit.
    val direct = delta.filterNot(_.parts == List("generation"))
    val explained = propagate(direct, nodes, _ => true)
    val remaining = delta.filterNot(c => explained.contains(c.node.id))
    val reviewPaths = propagate(remaining, nodes, _ => true) ++ explained
    val proofOnly = Set("contract", "proof", "verifier")
    val runtime = delta.filter(c => c.node.kind != "test" && c.parts.exists(p => !proofOnly(p)))
    val runtimePaths = propagate(runtime, nodes, k => k != "contract" && k != "generation")
    val proofPaths = propagate(delta.filterNot(_.node.kind == "test"), nodes, k => k != "owner" && k != "generation")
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
    val artifacts = current.program.toOption.toList.filter(_ => !library).flatMap { p =>
      inspectArtifacts(p, old, now, backend, storage, context)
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
      artifacts,
      proofs,
      relink,
      diagnostics = current.program.left.toOption.toList.flatMap(_.diagnostics)
    )

  private def inspectArtifacts(
      p: ProgramDef,
      old: ProgramSnapshot,
      now: ProgramSnapshot,
      backend: LanguageBackend,
      storage: BlockStorage,
      context: ProofContext
  ): List[ArtifactDecision] =
    val blocks = p.blocks.map(b => b.name -> b).toMap
    now.declarations.filter(d => d.reachable && d.generation.isDefined).map { d =>
      val block = blocks(d.name)
      val changed = old.index.get(d.id).flatMap(_.generation) != d.generation
      val bundled = backend.stdlib.tryLoadBlock(block, p.structs).nonEmpty
      lazy val cached = storage.inspectArtifact(block, p.structs)
      val state = if bundled then "bundled" else cached.state.toString.toLowerCase(java.util.Locale.ROOT)
      val reason =
        if bundled then "Matching bundled implementation"
        else cached.explanation.getOrElse("Matching pinned implementation")
      val verified = Option.when(d.contracted)(storage.inspectVerified(block, p.structs, context))
      val action = verified.map { v =>
        if BlockImplementation.validateSignature(block).isLeft then "unsupported"
        else if v.toOption.isDefined then "reuse"
        else "regenerate"
      }
      ArtifactDecision(
        d.name,
        changed,
        if bundled || cached.toOption.isDefined then "reuse" else "regenerate",
        state,
        reason,
        action,
        verified.map(_.state.toString.toLowerCase(java.util.Locale.ROOT)),
        verified.flatMap(_.explanation)
      )
    }
