@import std/foundation.md
@import std/runtime/http.md

# HTTP Echo

Minimal blocking HTTP server that echoes request bodies.

### Flow: responseBody(method: string, body: string) -> result: string
isPost = eqString(method, "POST")
result = if isPost then body else "Send a POST body.\n"

### Flow: responseStatus(method: string) -> result: int
isPost = eqString(method, "POST")
result = if isPost then 200 else 405

### Flow: Main(port: int) -> unit
@effects http.listen, http.accept, http.read, http.write, http.close
server = httpListen(port)
while true:
  conn = httpAccept(server)
  method = httpMethod(conn)
  body = httpBody(conn)
  status = responseStatus(method)
  response = responseBody(method, body)
  httpSendText(conn, status, response)
  httpClose(conn)
