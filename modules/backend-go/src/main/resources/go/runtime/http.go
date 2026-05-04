var (
  formosaHTTPMu sync.Mutex
  formosaHTTPNext int32 = 1
  formosaHTTPServers = map[int32]net.Listener{}
  formosaHTTPConns = map[int32]*formosaHTTPConn{}
)

type formosaHTTPConn struct {
  conn net.Conn
  reader *bufio.Reader
  request *http.Request
  body string
}

func formosaHTTPHandle() int32 {
  formosaHTTPMu.Lock()
  defer formosaHTTPMu.Unlock()
  handle := formosaHTTPNext
  formosaHTTPNext++
  return handle
}

func httpListen(port int32) int32 {
  listener, err := net.Listen("tcp", fmt.Sprintf(":%d", port))
  if err != nil {
    return -1
  }
  handle := formosaHTTPHandle()
  formosaHTTPMu.Lock()
  formosaHTTPServers[handle] = listener
  formosaHTTPMu.Unlock()
  return handle
}

func httpAccept(server int32) int32 {
  formosaHTTPMu.Lock()
  listener := formosaHTTPServers[server]
  formosaHTTPMu.Unlock()
  if listener == nil {
    return -1
  }
  conn, err := listener.Accept()
  if err != nil {
    return -1
  }
  handle := formosaHTTPHandle()
  formosaHTTPMu.Lock()
  formosaHTTPConns[handle] = &formosaHTTPConn{conn: conn, reader: bufio.NewReader(conn)}
  formosaHTTPMu.Unlock()
  return handle
}

func formosaHTTPRequest(conn int32) *formosaHTTPConn {
  formosaHTTPMu.Lock()
  state := formosaHTTPConns[conn]
  formosaHTTPMu.Unlock()
  if state == nil {
    return nil
  }
  if state.request == nil {
    req, err := http.ReadRequest(state.reader)
    if err != nil {
      return state
    }
    state.request = req
    if req.Body != nil {
      body, _ := io.ReadAll(req.Body)
      state.body = string(body)
      req.Body.Close()
    }
  }
  return state
}

func httpMethod(conn int32) string {
  state := formosaHTTPRequest(conn)
  if state == nil || state.request == nil {
    return ""
  }
  return state.request.Method
}

func httpPath(conn int32) string {
  state := formosaHTTPRequest(conn)
  if state == nil || state.request == nil {
    return ""
  }
  return state.request.URL.RequestURI()
}

func httpHeader(conn int32, name string) string {
  state := formosaHTTPRequest(conn)
  if state == nil || state.request == nil {
    return ""
  }
  return state.request.Header.Get(name)
}

func httpBody(conn int32) string {
  state := formosaHTTPRequest(conn)
  if state == nil {
    return ""
  }
  return state.body
}

func httpSend(conn int32, status int32, contentType string, body string) {
  formosaHTTPMu.Lock()
  state := formosaHTTPConns[conn]
  formosaHTTPMu.Unlock()
  if state == nil {
    return
  }
  reason := strings.TrimSpace(http.StatusText(int(status)))
  if reason == "" {
    reason = "OK"
  }
  fmt.Fprintf(state.conn, "HTTP/1.1 %d %s\r\nContent-Type: %s\r\nContent-Length: %d\r\nConnection: close\r\n\r\n%s", status, reason, contentType, len([]byte(body)), body)
}

func httpClose(handle int32) {
  formosaHTTPMu.Lock()
  listener := formosaHTTPServers[handle]
  delete(formosaHTTPServers, handle)
  state := formosaHTTPConns[handle]
  delete(formosaHTTPConns, handle)
  formosaHTTPMu.Unlock()
  if listener != nil {
    listener.Close()
  }
  if state != nil && state.conn != nil {
    state.conn.Close()
  }
}
