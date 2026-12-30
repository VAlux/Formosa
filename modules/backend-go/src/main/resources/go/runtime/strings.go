func strings_length(text string) int32 {
  return int32(min(utf8.RuneCountInString(text), 2147483647))
}
