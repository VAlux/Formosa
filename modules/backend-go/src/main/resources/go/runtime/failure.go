// The terminal runtime replaces this to leave the terminal usable.
var __formosa_cleanup = func() {}

type __formosa_failure string

func __formosa_index(index int32, size int32, place string) int32 {
  if index < 0 || index >= size {
    panic(__formosa_failure(fmt.Sprintf("%s: index %d is out of range for an array of length %d", place, index, size)))
  }
  return index
}

// Go only stops a panic in a function that is deferred directly.
func __formosa_recover() {
  failure := recover()
  if failure == nil {
    return
  }
  __formosa_cleanup()
  fmt.Fprintf(os.Stderr, "Runtime error: %v\n", failure)
  os.Exit(2)
}
