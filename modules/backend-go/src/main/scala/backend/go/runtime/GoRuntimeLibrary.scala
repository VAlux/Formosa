package runtime

import lang.model.BuiltinDef
import _root_.backend.go.source.GoSourceTemplateEngine

object GoRuntimeLibrary:
  def render(requiredBuiltins: Iterable[BuiltinDef]): Option[String] =
    val families = requiredBuiltins.map(_.runtimeFamily).toSet
    if families.isEmpty then None
    else
      val imports = families.flatMap(importsFor).toList
      val body = families.toList.sorted.flatMap(sourceFor).distinct.mkString("\n\n")
      Some(GoSourceTemplateEngine.renderGoFile(imports, body))

  private def importsFor(family: String): Set[String] = family match
    case "env"      => Set("os")
    case "fs"       => Set("io", "os", "unicode/utf8")
    case "http"     => Set("bufio", "fmt", "io", "net", "net/http", "strings", "sync")
    case "log"      => Set("log")
    case "process"  => Set("bytes", "os", "os/exec")
    case "random"   => Set("crypto/rand", "math/big", "time")
    case "terminal" => Set("bufio", "fmt", "os", "strings")
    case "time"     => Set("time")
    case _           => Set.empty

  private def sourceFor(family: String): List[String] = family match
    case "env"      => List(envSource)
    case "fs"       => List(errorCodeSource, fsSource)
    case "http"     => List(httpSource)
    case "log"      => List(logSource)
    case "process"  => List(errorCodeSource, processSource)
    case "random"   => List(randomSource)
    case "terminal" => List(terminalSource)
    case "time"     => List(timeSource)
    case _           => Nil

  private val errorCodeSource =
    """|func formosaErrCode(err error) int32 {
       |  if err == nil {
       |    return 0
       |  }
       |  return 1
       |}""".stripMargin

  private val envSource =
    """|func envGet(name string) EnvGetResult {
       |  value, found := os.LookupEnv(name)
       |  return EnvGetResult{Found: found, Value: value}
       |}
       |
       |func envHas(name string) bool {
       |  _, found := os.LookupEnv(name)
       |  return found
       |}
       |
       |func envSet(name string, value string) bool {
       |  return os.Setenv(name, value) == nil
       |}
       |
       |func envUnset(name string) bool {
       |  return os.Unsetenv(name) == nil
       |}""".stripMargin

  private val fsSource =
    """|func fsStat(path string) FsStatResult {
       |  info, err := os.Stat(path)
       |  if err != nil {
       |    if os.IsNotExist(err) {
       |      return FsStatResult{Ok: true, Code: 0, Exists: false}
       |    }
       |    return FsStatResult{Ok: false, Code: formosaErrCode(err), Exists: false}
       |  }
       |  return FsStatResult{
       |    Ok: true,
       |    Code: 0,
       |    Exists: true,
       |    IsFile: info.Mode().IsRegular(),
       |    IsDir: info.IsDir(),
       |    Size: info.Size(),
       |  }
       |}
       |
       |func fsReadText(path string) FsReadTextResult {
       |  content, err := os.ReadFile(path)
       |  if err != nil {
       |    return FsReadTextResult{Ok: false, Code: formosaErrCode(err)}
       |  }
       |  if !utf8.Valid(content) {
       |    return FsReadTextResult{Ok: false, Code: 1}
       |  }
       |  return FsReadTextResult{Ok: true, Code: 0, Content: string(content)}
       |}
       |
       |func fsWriteText(path string, content string) FsWriteResult {
       |  err := os.WriteFile(path, []byte(content), 0644)
       |  if err != nil {
       |    return FsWriteResult{Ok: false, Code: formosaErrCode(err)}
       |  }
       |  return FsWriteResult{Ok: true, Code: 0, BytesWritten: int64(len([]byte(content)))}
       |}
       |
       |func fsAppendText(path string, content string) FsWriteResult {
       |  file, err := os.OpenFile(path, os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0644)
       |  if err != nil {
       |    return FsWriteResult{Ok: false, Code: formosaErrCode(err)}
       |  }
       |  defer file.Close()
       |  n, err := io.WriteString(file, content)
       |  if err != nil {
       |    return FsWriteResult{Ok: false, Code: formosaErrCode(err), BytesWritten: int64(n)}
       |  }
       |  return FsWriteResult{Ok: true, Code: 0, BytesWritten: int64(n)}
       |}
       |
       |func fsReadBytes(path string) FsReadBytesResult {
       |  content, err := os.ReadFile(path)
       |  if err != nil {
       |    return FsReadBytesResult{Ok: false, Code: formosaErrCode(err)}
       |  }
       |  return FsReadBytesResult{Ok: true, Code: 0, Content: content}
       |}
       |
       |func fsWriteBytes(path string, content []byte) FsWriteResult {
       |  err := os.WriteFile(path, content, 0644)
       |  if err != nil {
       |    return FsWriteResult{Ok: false, Code: formosaErrCode(err)}
       |  }
       |  return FsWriteResult{Ok: true, Code: 0, BytesWritten: int64(len(content))}
       |}
       |
       |func fsAppendBytes(path string, content []byte) FsWriteResult {
       |  file, err := os.OpenFile(path, os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0644)
       |  if err != nil {
       |    return FsWriteResult{Ok: false, Code: formosaErrCode(err)}
       |  }
       |  defer file.Close()
       |  n, err := file.Write(content)
       |  if err != nil {
       |    return FsWriteResult{Ok: false, Code: formosaErrCode(err), BytesWritten: int64(n)}
       |  }
       |  return FsWriteResult{Ok: true, Code: 0, BytesWritten: int64(n)}
       |}
       |
       |func fsCurrentDir() FsPathResult {
       |  path, err := os.Getwd()
       |  if err != nil {
       |    return FsPathResult{Ok: false, Code: formosaErrCode(err)}
       |  }
       |  return FsPathResult{Ok: true, Code: 0, Path: path}
       |}
       |
       |func fsCreateDir(path string) FsOpResult {
       |  err := os.Mkdir(path, 0755)
       |  if err != nil && !os.IsExist(err) {
       |    return FsOpResult{Ok: false, Code: formosaErrCode(err)}
       |  }
       |  return FsOpResult{Ok: true, Code: 0}
       |}
       |
       |func fsRemoveFile(path string) FsOpResult {
       |  err := os.Remove(path)
       |  if err != nil {
       |    return FsOpResult{Ok: false, Code: formosaErrCode(err)}
       |  }
       |  return FsOpResult{Ok: true, Code: 0}
       |}
       |
       |func fsRemoveDir(path string) FsOpResult {
       |  err := os.Remove(path)
       |  if err != nil {
       |    return FsOpResult{Ok: false, Code: formosaErrCode(err)}
       |  }
       |  return FsOpResult{Ok: true, Code: 0}
       |}
       |
       |func fsRename(from string, to string) FsOpResult {
       |  err := os.Rename(from, to)
       |  if err != nil {
       |    return FsOpResult{Ok: false, Code: formosaErrCode(err)}
       |  }
       |  return FsOpResult{Ok: true, Code: 0}
       |}""".stripMargin

  private val httpSource =
    """|var (
       |  formosaHTTPMu sync.Mutex
       |  formosaHTTPNext int32 = 1
       |  formosaHTTPServers = map[int32]net.Listener{}
       |  formosaHTTPConns = map[int32]*formosaHTTPConn{}
       |)
       |
       |type formosaHTTPConn struct {
       |  conn net.Conn
       |  reader *bufio.Reader
       |  request *http.Request
       |  body string
       |}
       |
       |func formosaHTTPHandle() int32 {
       |  formosaHTTPMu.Lock()
       |  defer formosaHTTPMu.Unlock()
       |  handle := formosaHTTPNext
       |  formosaHTTPNext++
       |  return handle
       |}
       |
       |func httpListen(port int32) int32 {
       |  listener, err := net.Listen("tcp", fmt.Sprintf(":%d", port))
       |  if err != nil {
       |    return -1
       |  }
       |  handle := formosaHTTPHandle()
       |  formosaHTTPMu.Lock()
       |  formosaHTTPServers[handle] = listener
       |  formosaHTTPMu.Unlock()
       |  return handle
       |}
       |
       |func httpAccept(server int32) int32 {
       |  formosaHTTPMu.Lock()
       |  listener := formosaHTTPServers[server]
       |  formosaHTTPMu.Unlock()
       |  if listener == nil {
       |    return -1
       |  }
       |  conn, err := listener.Accept()
       |  if err != nil {
       |    return -1
       |  }
       |  handle := formosaHTTPHandle()
       |  formosaHTTPMu.Lock()
       |  formosaHTTPConns[handle] = &formosaHTTPConn{conn: conn, reader: bufio.NewReader(conn)}
       |  formosaHTTPMu.Unlock()
       |  return handle
       |}
       |
       |func formosaHTTPRequest(conn int32) *formosaHTTPConn {
       |  formosaHTTPMu.Lock()
       |  state := formosaHTTPConns[conn]
       |  formosaHTTPMu.Unlock()
       |  if state == nil {
       |    return nil
       |  }
       |  if state.request == nil {
       |    req, err := http.ReadRequest(state.reader)
       |    if err != nil {
       |      return state
       |    }
       |    state.request = req
       |    if req.Body != nil {
       |      body, _ := io.ReadAll(req.Body)
       |      state.body = string(body)
       |      req.Body.Close()
       |    }
       |  }
       |  return state
       |}
       |
       |func httpMethod(conn int32) string {
       |  state := formosaHTTPRequest(conn)
       |  if state == nil || state.request == nil {
       |    return ""
       |  }
       |  return state.request.Method
       |}
       |
       |func httpPath(conn int32) string {
       |  state := formosaHTTPRequest(conn)
       |  if state == nil || state.request == nil {
       |    return ""
       |  }
       |  return state.request.URL.RequestURI()
       |}
       |
       |func httpHeader(conn int32, name string) string {
       |  state := formosaHTTPRequest(conn)
       |  if state == nil || state.request == nil {
       |    return ""
       |  }
       |  return state.request.Header.Get(name)
       |}
       |
       |func httpBody(conn int32) string {
       |  state := formosaHTTPRequest(conn)
       |  if state == nil {
       |    return ""
       |  }
       |  return state.body
       |}
       |
       |func httpSend(conn int32, status int32, contentType string, body string) {
       |  formosaHTTPMu.Lock()
       |  state := formosaHTTPConns[conn]
       |  formosaHTTPMu.Unlock()
       |  if state == nil {
       |    return
       |  }
       |  reason := strings.TrimSpace(http.StatusText(int(status)))
       |  if reason == "" {
       |    reason = "OK"
       |  }
       |  fmt.Fprintf(state.conn, "HTTP/1.1 %d %s\r\nContent-Type: %s\r\nContent-Length: %d\r\nConnection: close\r\n\r\n%s", status, reason, contentType, len([]byte(body)), body)
       |}
       |
       |func httpClose(handle int32) {
       |  formosaHTTPMu.Lock()
       |  listener := formosaHTTPServers[handle]
       |  delete(formosaHTTPServers, handle)
       |  state := formosaHTTPConns[handle]
       |  delete(formosaHTTPConns, handle)
       |  formosaHTTPMu.Unlock()
       |  if listener != nil {
       |    listener.Close()
       |  }
       |  if state != nil && state.conn != nil {
       |    state.conn.Close()
       |  }
       |}""".stripMargin

  private val logSource =
    """|func logInfo(message string) {
       |  log.Print("[INFO] " + message)
       |}
       |
       |func logWarn(message string) {
       |  log.Print("[WARN] " + message)
       |}
       |
       |func logError(message string) {
       |  log.Print("[ERROR] " + message)
       |}""".stripMargin

  private val processSource =
    """|func formosaShellCommand(command string) *exec.Cmd {
       |  return exec.Command("sh", "-c", command)
       |}
       |
       |func processRun(command string) ProcessRunResult {
       |  out, err := formosaShellCommand(command).Output()
       |  if err != nil {
       |    code := int32(1)
       |    if exitErr, ok := err.(*exec.ExitError); ok {
       |      code = int32(exitErr.ExitCode())
       |    }
       |    return ProcessRunResult{Ok: false, Code: code, Out: string(out)}
       |  }
       |  return ProcessRunResult{Ok: true, Code: 0, Out: string(out)}
       |}
       |
       |func processRunCapture(command string) ProcessRunResult {
       |  cmd := formosaShellCommand(command)
       |  var stdout bytes.Buffer
       |  var stderr bytes.Buffer
       |  cmd.Stdout = &stdout
       |  cmd.Stderr = &stderr
       |  err := cmd.Run()
       |  if err != nil {
       |    code := int32(1)
       |    if exitErr, ok := err.(*exec.ExitError); ok {
       |      code = int32(exitErr.ExitCode())
       |    }
       |    return ProcessRunResult{Ok: false, Code: code, Out: stdout.String(), Err: stderr.String()}
       |  }
       |  return ProcessRunResult{Ok: true, Code: 0, Out: stdout.String(), Err: stderr.String()}
       |}
       |
       |func processExit(code int32) {
       |  os.Exit(int(code))
       |}""".stripMargin

  private val randomSource =
    """|func randomInt() int32 {
       |  n, err := rand.Int(rand.Reader, big.NewInt(2147483647))
       |  if err != nil {
       |    return int32(time.Now().UnixNano())
       |  }
       |  return int32(n.Int64())
       |}
       |
       |func randomIntBetween(lower int32, upper int32) int32 {
       |  lo := lower
       |  hi := upper
       |  if hi < lo {
       |    lo, hi = hi, lo
       |  }
       |  span := int64(hi) - int64(lo) + 1
       |  if span <= 0 {
       |    return lo
       |  }
       |  n, err := rand.Int(rand.Reader, big.NewInt(span))
       |  if err != nil {
       |    return lo
       |  }
       |  return lo + int32(n.Int64())
       |}""".stripMargin

  private val terminalSource =
    """|func printLine(line string) {
       |  fmt.Println(line)
       |}
       |
       |func terminalWrite(text string) {
       |  fmt.Print(text)
       |}
       |
       |func readLine(prompt string) string {
       |  fmt.Print(prompt)
       |  reader := bufio.NewReader(os.Stdin)
       |  line, err := reader.ReadString('\n')
       |  if err != nil && len(line) == 0 {
       |    return ""
       |  }
       |  return strings.TrimRight(line, "\r\n")
       |}""".stripMargin

  private val timeSource =
    """|func sleepMs(ms int32) {
       |  if ms <= 0 {
       |    return
       |  }
       |  time.Sleep(time.Duration(ms) * time.Millisecond)
       |}
       |
       |func nowMs() int64 {
       |  return time.Now().UnixNano() / int64(time.Millisecond)
       |}
       |
       |func nowUnixMs() int64 {
       |  return time.Now().UnixMilli()
       |}""".stripMargin
