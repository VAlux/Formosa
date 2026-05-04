func formosaErrCode(err error) int32 {
  if err == nil {
    return 0
  }
  return 1
}
