// The aliases keep a flow named 'cmp' or 'slices' in the same package valid.
import __formosa_cmp "cmp"
import __formosa_slices "slices"

// Returns a new list, because lists never change. Items with equal keys keep their order. Strings compare by code point,
// which is also the order of their UTF-8 bytes.
func __formosa_sort[T any, K __formosa_cmp.Ordered](items []T, keys []K) []T {
  positions := make([]int, len(items))
  for i := range positions {
    positions[i] = i
  }
  __formosa_slices.SortStableFunc(positions, func(a, b int) int { return __formosa_cmp.Compare(keys[a], keys[b]) })
  sorted := make([]T, len(items))
  for i, position := range positions {
    sorted[i] = items[position]
  }
  return sorted
}
