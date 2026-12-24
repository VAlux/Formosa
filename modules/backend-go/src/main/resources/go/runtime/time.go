// time.Since uses the monotonic clock, so nowMs keeps moving forward when the system clock changes.
var formosaClockStart = time.Now()

func sleepMs(ms int32) {
  if ms <= 0 {
    return
  }
  time.Sleep(time.Duration(ms) * time.Millisecond)
}

func nowMs() int64 {
  return formosaClockStart.UnixMilli() + time.Since(formosaClockStart).Milliseconds()
}

func nowUnixMs() int64 {
  return time.Now().UnixMilli()
}

func formatLocalTime(unixMs int64, layout string) string {
  local := time.UnixMilli(unixMs).Local()
  switch layout {
  case "date":
    return local.Format("2006-01-02")
  case "time":
    return local.Format("15:04")
  case "datetime":
    return local.Format("2006-01-02 15:04")
  case "timestamp":
    return local.Format(time.RFC3339)
  default:
    return ""
  }
}
