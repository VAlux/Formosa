func widenInt(value int32) int64 {
  return int64(value)
}

func narrowLong(value int64) int32 {
  if value < -2147483648 {
    return -2147483648
  }
  if value > 2147483647 {
    return 2147483647
  }
  return int32(value)
}

func stringLength(text string) int32 {
  return narrowLong(int64(utf8.RuneCountInString(text)))
}

func stringRepeat(text string, count int32) string {
  if count <= 0 {
    return ""
  }
  return strings.Repeat(text, int(count))
}

func stringTrim(text string) string {
  return strings.TrimSpace(text)
}

func stringContains(text, part string) bool {
  return strings.Contains(text, part)
}

func stringLines(text string) []string {
  if text == "" {
    return []string{}
  }
  normalized := strings.ReplaceAll(text, "\r\n", "\n")
  return strings.Split(strings.TrimSuffix(normalized, "\n"), "\n")
}

func lowercase(text string) string {
  return strings.ToLower(text)
}

func characters(text string) []string {
  return strings.Split(text, "")
}

func decimalValue(text string) float32 {
  value, err := strconv.ParseFloat(text, 32)
  if err != nil {
    return 0
  }
  return float32(value)
}

func trustedHtml(text string) string {
  return text
}

func htmlText(page string) string {
  return page
}
