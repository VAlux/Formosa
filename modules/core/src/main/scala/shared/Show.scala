package shared

trait Show[A]:
  extension (a: A) def show(): String
