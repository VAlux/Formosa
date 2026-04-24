package lang.model.test

/** Assertion operator supported in `expect` statements inside callable tests. */
enum TestCompareOp derives CanEqual:
  case Eq
  case Neq
  case Lt
  case Lte
  case Gt
  case Gte
