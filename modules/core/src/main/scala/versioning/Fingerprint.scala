package versioning

import lang.SourceRef
import lang.model.FormosaType
import lang.model.flow.{Flow, FlowExpr, FlowLiteral, Generic}
import lang.model.test.TestStmt
import lang.verification.ContractClause
import ujson.{Arr, Str, Value}
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest

object Fingerprint:
  def digest(text: String): String =
    java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)))

  def hash(value: Any): String = digest(canonical(value).render())

  /** Encode the syntax tree structurally. Generated IDs and positions cannot change its meaning. Enum membership is
    * tracked on the type node, independently of each use of a variant.
    */
  def canonical(value: Any): Value = value match
    case _: SourceRef                             => ujson.Null
    case t: FormosaType                           => Str(t.render)
    // A written type changes the hash only where there is one, so programs without them keep their hashes.
    case Flow.FlowBinding(name, value, None)      => Arr("FlowBinding", Arr(name, canonical(value)))
    case Flow.LoopBinding(name, value, None)      => Arr("LoopBinding", Arr(name, canonical(value)))
    // The same holds for type parameters.
    case g: (Generic & Product) if g.params.isEmpty =>
      Arr(g.productPrefix, Arr.from(g.productIterator.toList.init.map(canonical)))
    case FlowExpr.Call(_, name, args)             => Arr("Call", name, canonical(args))
    case FlowExpr.Binary(op, left, right, _)      => Arr("Binary", op.token, canonical(left), canonical(right))
    case FlowExpr.StructUpdate(base, fields, _, _) => Arr("StructUpdate", canonical(base), canonical(fields))
    case FlowExpr.Index(target, index, _)         => Arr("Index", Arr(canonical(target), canonical(index)))
    // Arrays keep the shape from before lists existed, for stable snapshot fingerprints.
    case FlowExpr.ArrayLiteral(items, None, _)    => Arr("ArrayLiteral", Arr(canonical(items)))
    case FlowExpr.ArrayLiteral(items, Some(t), _) => Arr("ListLiteral", canonical(t), canonical(items))
    case FlowExpr.Method(target, name, args, _, _) => Arr("Method", name, canonical(target), canonical(args))
    case FlowExpr.Negate(arg, _)                  => Arr("Negate", canonical(arg))
    case FlowExpr.Format(parts, _, _)             => Arr("Format", canonical(parts))
    case TestStmt.Expect(assertion, _)            => Arr("Expect", canonical(assertion))
    case FlowLiteral.Pattern(name, membership, _) => Arr("Pattern", name, membership)
    // Constants already appear by value in the predicate. This shape also matches fingerprints in existing exports.
    case ContractClause(predicate, source, proof, _) =>
      Arr("ContractClause", Arr(canonical(predicate), canonical(source), canonical(proof)))
    case xs: Set[?]                               => Arr.from(xs.iterator.map(canonical).toList.sortBy(_.render()))
    case xs: Iterable[?]                          => Arr.from(xs.iterator.map(canonical))
    case p: Product                               => Arr(p.productPrefix, Arr.from(p.productIterator.map(canonical)))
    case other                                    => Str(other.toString)
