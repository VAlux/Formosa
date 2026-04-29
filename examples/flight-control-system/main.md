@import std/runtime/http.md
@import std/runtime/terminal.md
@import std/foundation.md
@import config.md
@import api.md

# Flight Control System

Self-contained browser application for managing flights for a small airline.

The native runtime sends one HTML document with inline CSS, inline JavaScript,
and embedded seed flight data. After the initial page load, all management
actions happen instantly in JavaScript state with no forms, no fetch calls, and
no API routes.

### Flow: printBanner(text: AppText, port: int) -> unit
@effects terminal.write

message = "listening on http://localhost:${port}"
printLine(message)

### Flow: Main(port: int) -> unit
@effects http.listen, http.accept, http.write, http.close, terminal.write

config = flightControlConfig()
server = httpListen(port)
printBanner(config.text, port)

while gte(server, 0):
  conn = httpAccept(server)
  response = responseForRequest(config)
  httpSend(conn, response.status, response.contentType, response.body)
  httpClose(conn)
