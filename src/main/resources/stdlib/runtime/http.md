# Runtime HTTP

Host-backed HTTP server capabilities.

### Builtin: httpListen(port: int) -> server: int
@effects http.listen
Starts a blocking TCP listener on the given port and returns a server handle.
Returns `-1` when the socket cannot be created, bound, or listened on.

### Builtin: httpAccept(server: int) -> conn: int
@effects http.accept
Blocks until one client connects to `server` and returns a connection handle.
Returns `-1` on accept failure.

### Builtin: httpMethod(conn: int) -> method: string
@effects http.read
Reads and parses the request line for `conn` if needed and returns the HTTP method token.
Returns the empty string on parse failure.

### Builtin: httpPath(conn: int) -> path: string
@effects http.read
Reads and parses the request line for `conn` if needed and returns the request path.
Returns the empty string on parse failure.

### Builtin: httpHeader(conn: int, name: string) -> value: string
@effects http.read
Reads and parses the request headers for `conn` if needed and returns the value for `name`.
Returns the empty string when the header is missing.

### Builtin: httpBody(conn: int) -> body: string
@effects http.read
Reads and returns the request body as text.
Returns the empty string when no body was sent or parsing fails.

### Builtin: httpSend(conn: int, status: int, contentType: string, body: string) -> unit
@effects http.write
Writes a minimal HTTP/1.1 response to `conn`.
The provider should send a `Connection: close` header.

### Builtin: httpClose(conn: int) -> unit
@effects http.close
Closes a connection or server handle.

### Flow: httpSendText(conn: int, status: int, body: string) -> unit
@effects http.write
httpSend(conn, status, "text/plain; charset=utf-8", body)

### Flow: httpSendHtml(conn: int, status: int, body: string) -> unit
@effects http.write
httpSend(conn, status, "text/html; charset=utf-8", body)

### Flow: httpSendJson(conn: int, status: int, body: string) -> unit
@effects http.write
httpSend(conn, status, "application/json; charset=utf-8", body)
