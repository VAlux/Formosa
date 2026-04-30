@import std/runtime/http.md
@import std/runtime/terminal.md
@import std/foundation.md
@import config.md
@import api.md

# Flight Control System

Self-contained browser application for managing flights for a small airline.

The native runtime sends one HTML document with inline CSS, inline JavaScript,
embedded seed flight data, and exposes a small transition policy API used by
the browser before changing a flight status.

### Effect: printBanner(text: AppText, port: int)

@effects terminal.write
Must print a text string to the console saying "${text.appName} running on http://localhost:${port}".

### Flow: Main(port: int) -> unit
@effects http.listen, http.accept, http.read, http.write, http.close, terminal.write

config = flightControlConfig()
server = httpListen(port)
printBanner(config.text, port)

while gte(server, 0):
  conn = httpAccept(server)
  method = httpMethod(conn)
  path = httpPath(conn)
  requestBody = httpBody(conn)
  response = responseForRequest(config, method, path, requestBody)
  httpSend(conn, response.status, response.contentType, response.body)
  httpClose(conn)
