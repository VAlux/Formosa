func sleepMs(ms int32) {
  if ms <= 0 {
    return
  }
  time.Sleep(time.Duration(ms) * time.Millisecond)
}

func nowMs() int64 {
  return time.Now().UnixNano() / int64(time.Millisecond)
}

func nowUnixMs() int64 {
  return time.Now().UnixMilli()
}
