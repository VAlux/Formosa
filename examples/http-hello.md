@import std/foundation.md
@import std/runtime/http.md

# HTTP Hello

Minimal blocking HTTP server sketch.

Routes:
- `GET /` returns `200` with a hello body.
- all other `GET` requests return `404`
- non-`GET` requests return `405`

### Flow: routeStatus(method: string, path: string) -> status: int
isGet = eqString(method, "GET")
isRoot = eqString(path, "/")
getStatus = if isRoot then 200 else 404
status = if isGet then getStatus else 405

### Flow: routeBody(method: string, path: string) -> body: string
isGet = eqString(method, "GET")
isRoot = eqString(path, "/")
getBody = if isRoot then "Hello from Formosa HTTP.\n" else "Not Found\n"
body = if isGet then getBody else "Method Not Allowed\n"

### Flow: Main(port: int) -> unit
@effects http.listen, http.accept, http.read, http.write, http.close
server = httpListen(port)
while true:
  conn = httpAccept(server)
  method = httpMethod(conn)
  path = httpPath(conn)
  status = routeStatus(method, path)
  body = routeBody(method, path)
  _ = httpSend(conn, status, "text/plain; charset=utf-8", body)
  _ = httpClose(conn)
