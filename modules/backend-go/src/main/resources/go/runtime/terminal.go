func printLine(line string) {
  fmt.Println(line)
}

func terminalWrite(text string) {
  if strings.Contains(text, terminalEnterFullScreen) {
    terminalFullScreen.Store(true)
  }
  fmt.Print(text)
  if strings.Contains(text, terminalLeaveFullScreen) {
    terminalFullScreen.Store(false)
  }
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

const terminalEnterFullScreen = "\x1b[?1049h"
const terminalLeaveFullScreen = "\x1b[?1049l"
const terminalShowCursor = "\x1b[?25h"

var terminalFullScreen atomic.Bool
var terminalOriginalState string
var terminalRawEnabled bool
var terminalStdinNonblocking bool
var terminalSignals chan os.Signal

func init() {
  __formosa_cleanup = terminalCleanup
}

func terminalCleanup() {
  if terminalFullScreen.Load() {
    fmt.Print(terminalShowCursor + terminalLeaveFullScreen)
  }
  if terminalRawEnabled {
    terminalResetMode()
  }
}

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

  // With min 0 and time 0, a read returns at once when no key is waiting. O_NONBLOCK would also apply
  // to stdout, which shares the terminal, and cut long writes short.
  if terminalStty("cbreak", "-echo", "min", "0", "time", "0") != nil {
    // Without a terminal, stdin is a pipe or file that is separate from stdout.
    terminalStdinNonblocking = syscall.SetNonblock(int(os.Stdin.Fd()), true) == nil
  }
  terminalRawEnabled = true

  // Leave the terminal usable when the program is stopped before it calls terminalRestore.
  signals := make(chan os.Signal, 1)
  terminalSignals = signals
  signal.Notify(signals, syscall.SIGINT, syscall.SIGTERM, syscall.SIGHUP)
  go func() {
    if received, ok := <-signals; ok {
      terminalCleanup()
      os.Exit(128 + int(received.(syscall.Signal)))
    }
  }()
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

  signal.Stop(terminalSignals)
  close(terminalSignals)
  terminalResetMode()
  terminalRawEnabled = false
}

func terminalResetMode() {
  if terminalStdinNonblocking {
    _ = syscall.SetNonblock(int(os.Stdin.Fd()), false)
    terminalStdinNonblocking = false
  }
  if terminalOriginalState != "" {
    _ = terminalStty(terminalOriginalState)
  } else {
    _ = terminalStty("sane")
  }
}
