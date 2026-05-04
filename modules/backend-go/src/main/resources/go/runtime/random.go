func randomInt() int32 {
  n, err := rand.Int(rand.Reader, big.NewInt(2147483647))
  if err != nil {
    return int32(time.Now().UnixNano())
  }
  return int32(n.Int64())
}

func randomIntBetween(lower int32, upper int32) int32 {
  lo := lower
  hi := upper
  if hi < lo {
    lo, hi = hi, lo
  }
  span := int64(hi) - int64(lo) + 1
  if span <= 0 {
    return lo
  }
  n, err := rand.Int(rand.Reader, big.NewInt(span))
  if err != nil {
    return lo
  }
  return lo + int32(n.Int64())
}
