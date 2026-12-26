// The terminal runtime replaces this to leave the terminal usable.
var __formosa_cleanup = func() {}

type __formosa_failure string

func __formosa_index(index int32, size int32, place string) int32 {
  if index < 0 || index >= size {
    panic(__formosa_failure(fmt.Sprintf("%s: index %d is out of range for an array of length %d", place, index, size)))
  }
  return index
}

func __formosa_item[T any](items []T, index int32, place string) T {
  if index < 0 || int(index) >= len(items) {
    panic(__formosa_failure(fmt.Sprintf("%s: index %d is out of range for a list of length %d", place, index, len(items))))
  }
  return items[index]
}

// Ends of the lists that __formosa_join returned most recently, as pointers to their last items.
var __formosa_ends [8]any
var __formosa_next_end int

// Lists never change, so a join copies the first list. A loop that adds one item at a time would then take quadratic time.
// If the first list ends where an earlier join ended, no other list uses the memory after it, so it can grow in place.
// Generated flows run on one goroutine, and block code only sees copies.
func __formosa_join[T any](a []T, b ...T) []T {
  if len(b) == 0 {
    return a
  }
  slot := -1
  if len(a) > 0 {
    var end any = &a[len(a)-1]
    for i, known := range __formosa_ends {
      if known == end {
        slot = i
      }
    }
  }
  if slot < 0 {
    slot = __formosa_next_end
    __formosa_next_end = (slot + 1) % len(__formosa_ends)
    a = append(make([]T, 0, len(a)+len(b)), a...)
  }
  a = append(a, b...)
  __formosa_ends[slot] = &a[len(a)-1]
  return a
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
