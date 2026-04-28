@import std/runtime/http.md
@import std/runtime/fs.md
@import std/runtime/terminal.md
@import config.md
@import api.md

# Flight Control System

HTTP application for managing flights for a small airline.

It serves static vanilla HTML/CSS/JavaScript and
JSON API routes directly from the runtime. 
Flight data is persisted in a small JSON file under `.formosa/flight-control-system/flights.json`.

### Flow: printBanner(text: AppText, port: int) -> unit
@effects terminal.write

printLine("listening on http://localhost:${port}")

### Flow: prepareStore(config: AppConfig) -> ok: bool
@effects fs.write, fs.stat

fsCreateDir(config.store.rootDir)
fsCreateDir(config.store.appDir)
ok = ensureStoreFile(config, config.store.filePath)

### Flow: Main(port: int) -> unit
@effects http.listen, http.accept, http.read, http.write, http.close, fs.stat, fs.read, fs.write, terminal.write

config = flightControlConfig()
prepareStore(config)
server = httpListen(port)
printBanner(config.text, port)
path = config.store.filePath

while true:
  conn = httpAccept(server)
  method = httpMethod(conn)
  requestPath = httpPath(conn)
  body = httpBody(conn)
  response = responseForRequest(config, method, requestPath, body, path)
  httpSend(conn, response.status, response.contentType, response.body)
  httpClose(conn)
