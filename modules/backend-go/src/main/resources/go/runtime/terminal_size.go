func terminalSize() TerminalSize {
  out, err := terminalSttyOutput("size")
  if err != nil {
    return TerminalSize{}
  }
  var rows, cols int32
  if n, _ := fmt.Sscan(string(out), &rows, &cols); n != 2 || rows <= 0 || cols <= 0 {
    return TerminalSize{}
  }
  return TerminalSize{Ok: true, Rows: rows, Cols: cols}
}
