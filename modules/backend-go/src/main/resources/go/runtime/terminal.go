func printLine(line string) {
  fmt.Println(line)
}

func terminalWrite(text string) {
  fmt.Print(text)
}

func readLine(prompt string) string {
  fmt.Print(prompt)
  reader := bufio.NewReader(os.Stdin)
  line, err := reader.ReadString('\n')
  if err != nil && len(line) == 0 {
    return ""
  }
  return strings.TrimRight(line, "\r\n")
}

var terminalOriginalState string
var terminalRawEnabled bool

func terminalSttyOutput(args ...string) ([]byte, error) {
  cmd := exec.Command("stty", args...)
  cmd.Stdin = os.Stdin
  return cmd.Output()
}

func terminalStty(args ...string) error {
  cmd := exec.Command("stty", args...)
  cmd.Stdin = os.Stdin
  return cmd.Run()
}

func terminalEnableRaw() {
  if terminalRawEnabled {
    return
  }

  state, err := terminalSttyOutput("-g")
  if err == nil {
    terminalOriginalState = strings.TrimSpace(string(state))
  }

  _ = terminalStty("cbreak", "-echo")
  _ = syscall.SetNonblock(int(os.Stdin.Fd()), true)
  terminalRawEnabled = true
}

func readKey(timeoutMs int32) int32 {
  fd := int(os.Stdin.Fd())
  deadline := time.Now().Add(time.Duration(timeoutMs) * time.Millisecond)
  buffer := make([]byte, 1)

  for {
    n, err := syscall.Read(fd, buffer)
    if n == 1 {
      return int32(buffer[0])
    }
    if err != nil && err != syscall.EAGAIN && err != syscall.EWOULDBLOCK {
      return -1
    }
    if timeoutMs <= 0 || !time.Now().Before(deadline) {
      return -1
    }
    time.Sleep(5 * time.Millisecond)
  }
}

func terminalRestore() {
  if !terminalRawEnabled {
    return
  }

  _ = syscall.SetNonblock(int(os.Stdin.Fd()), false)
  if terminalOriginalState != "" {
    _ = terminalStty(terminalOriginalState)
  } else {
    _ = terminalStty("sane")
  }
  terminalRawEnabled = false
}
