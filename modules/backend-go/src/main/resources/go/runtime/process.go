func formosaShellCommand(command string) *exec.Cmd {
  return exec.Command("sh", "-c", command)
}

func processRun(command string) ProcessRunResult {
  out, err := formosaShellCommand(command).Output()
  if err != nil {
    code := int32(1)
    if exitErr, ok := err.(*exec.ExitError); ok {
      code = int32(exitErr.ExitCode())
    }
    return ProcessRunResult{Ok: false, Code: code, Out: string(out)}
  }
  return ProcessRunResult{Ok: true, Code: 0, Out: string(out)}
}

func processRunCapture(command string) ProcessRunResult {
  cmd := formosaShellCommand(command)
  var stdout bytes.Buffer
  var stderr bytes.Buffer
  cmd.Stdout = &stdout
  cmd.Stderr = &stderr
  err := cmd.Run()
  if err != nil {
    code := int32(1)
    if exitErr, ok := err.(*exec.ExitError); ok {
      code = int32(exitErr.ExitCode())
    }
    return ProcessRunResult{Ok: false, Code: code, Out: stdout.String(), Err: stderr.String()}
  }
  return ProcessRunResult{Ok: true, Code: 0, Out: stdout.String(), Err: stderr.String()}
}

func processExit(code int32) {
  os.Exit(int(code))
}
