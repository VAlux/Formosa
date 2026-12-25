# JSON, HTTP and browser assets

## Derive JSON codecs

Place `@derives json as encoder, decoder` before a struct's fields. Omit the comma and decoder for
encoding only. These are pure, compiler-generated functions. The decoder creates a type named
`<Struct>JsonResult` with `ok: bool`, `value: <Struct>` and `error: string`. Check `ok` before accessing
`value`. Decoding checks for required fields and fixed array lengths. The Go decoder can accept JSON
`null` for a scalar and leave its zero value, such as `""` or `0`. If the application must distinguish
null from zero, validate the raw input before decoding. Test malformed input as well.

```fz
struct Item
  @derives json as itemJson, readItem
  name: string
  count: int

flow Main(body: string) -> message: string
  decoded = readItem(body)
  message = if decoded.ok then decoded.value.name else "invalid"

  test round trip
    encoded = itemJson({name: "tea", count: 2})
    expect Main(encoded) == "tea"

  test missing fields
    expect Main("{}") == "invalid"
```

## Serve HTTP

Import `std/runtime/http.fz`. The server is blocking. Handles, ports and status codes are `int`.
Methods, request targets, header names, content types and bodies are strings.

| Call | Behavior | Effect |
| --- | --- | --- |
| `httpListen(port)` | Returns a server handle or -1 on failure | http.listen |
| `httpAccept(server)` | Returns a connection handle or -1 on failure | http.accept |
| `httpMethod(conn)`, `httpPath(conn)` | Read method and request URI, including any query string | http.read |
| `httpHeader(conn, name)`, `httpBody(conn)` | Read a header or body, possibly empty | http.read |
| `httpSend(conn, status, contentType, body)` | Send one response, return unit | http.write |
| `httpSendText`, `httpSendHtml`, `httpSendJson` | Take `(conn, status, body)`, choose a content type, return unit | http.write |
| `httpClose(handle)` | Close a connection or listener, return unit | http.close |

Separate routing from I/O. This example stops accepting on error and closes each valid handle.
For more routes, return a response struct from a pure helper and call `httpSend` once.

```fz
@import std/runtime/http.fz
@import std/foundation.fz

flow healthy(method: string, path: string) -> ok: bool
  ok = eqString(method, "GET") and eqString(path, "/health")

  test only get
    expect healthy("GET", "/health")
    expect not healthy("POST", "/health")

flow serve(conn: int) -> unit
  ok = healthy(httpMethod(conn), httpPath(conn))
  status = if ok then 200 else 404
  body = if ok then "ready" else "missing"
  httpSendText(conn, status, body)
  httpClose(conn)

flow Main(port: int) -> unit
  server = httpListen(port)
  var accepting = gte(server, 0)
  while accepting:
    conn = httpAccept(server)
    accepting := gte(conn, 0)
    accepting match
      case true: serve(conn)
  gte(server, 0) match
    case true: httpClose(server)
```

## Choose how to supply a page

**File in the project.** Use the prelude directive `@asset public/index.html as indexPage` before declarations.
Call `indexPage()` to get the embedded string. The file must exist relative to the declaring source when
parsing. To enable template substitution, use `@asset public/index.html as indexPage(title: string)` and
call `indexPage("Inventory")`. The template can use `{{title}}` for HTML-escaped strings, `{{{title}}}` for
trusted raw strings and `{{json item}}` for a declared JSON-compatible input. Dotted field paths work.
Choose escaping appropriate to the output context. These placeholders do not support array indexing.

**Literal or generated content beside the binary.** Use `static asset` for exact text and `asset` for a
file described in prose. Supply an `asset` file with `formosa implement main.fz page=page.html`, or let a model generate it. Use a zero-argument loader with `@content-type text/html`, `text/css` or
`text/javascript`. The optional `@path` is a relative directory without `..` segments. Deploy the written
files with the binary. A missing file is fatal at runtime. Return the loader's string through an HTTP route.

```fz
static asset styles()
  @content-type text/css
  @path ui
  body { font-family: system-ui }

static asset page()
  @content-type text/html
  @path ui
  <!doctype html>
  <style>${styles()}</style>
  <h1>Inventory</h1>

flow Main() -> html: string
  html = page()
```

This produces `ui/styles.css` and `ui/page.html`. In literal text, `${styles()}` inlines another asset at
link time. Only asset blocks are valid targets. Static references can nest without cycles. Generated text
is opaque. To generate the CSS instead, replace the first declaration with `asset styles()`, keep its
metadata and replace the CSS line with instructions for the desired stylesheet.
