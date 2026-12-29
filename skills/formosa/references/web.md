# JSON, HTTP and browser assets

## Derive JSON codecs

Place `@derives json as encoder, decoder` before a struct's fields. Omit the comma and decoder for
encoding only. These are pure, compiler-generated functions. The decoder creates a type named
`<Struct>JsonResult` with `ok: bool`, `value: <Struct>` and `error: string`. Check `ok` before accessing
`value`. Decoding checks for required fields and fixed array lengths, and rejects `null` for a list. The Go decoder can accept JSON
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
| `httpSendText`, `httpSendHtml`, `httpSendJson` | Take `(conn, status, body)`, choose a content type, return unit. `httpSendHtml` needs `html`, the others `string` | http.write |
| `httpClose(handle)` | Close a connection or listener, return unit | http.close |

Separate routing from I/O. This example stops accepting on error and closes each valid handle.
For more routes, return a response struct from a pure helper and call `httpSend` once.

```fz
@import std/runtime/http.fz

flow healthy(method: string, path: string) -> ok: bool
  ok = method == "GET" and path == "/health"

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
  var accepting = server >= 0
  while accepting:
    conn = httpAccept(server)
    accepting := conn >= 0
    if accepting:
      serve(conn)
  if server >= 0:
    httpClose(server)
```

## Build a page

A template returns `html`, which `httpSendHtml` sends. Keep loops and conditions in flows, and pass `html` or `list<html>` in.

```fz
@import std/foundation.fz

struct Item
  name: string
  link: string

static asset styles()
  @content-type text/css
  body { font-family: system-ui }

asset row(item: Item) -> html
  <li><a href="{{ item.link }}">{{ item.name }}</a></li>

asset page(count: int, rows: list<html>) -> html
  <!doctype html>
  <style>{{ styles() }}</style>
  <h1>{{ count }} items</h1>
  <ul>{{ rows }}</ul>

flow inventory(items: list<Item>) -> body: html
  body = page(items.length, items.map(i => row(i)))

  test escapes names
    text = htmlText(inventory([{name: "<b>", link: "/b"}]))
    expect stringContains(text, "<a href=\"/b\">&lt;b&gt;</a>")

flow Main() -> out: html
  out = inventory([{name: "Lamp", link: "/lamp"}])
```

- `{{ title }}` escapes a string, number or `bool` in text and quoted attributes. `html` and `list<html>` work only in text.
- `{{json item}}` puts a value into a script. Write it without quotes: `const item = {{json item}};`.
- `{{ styles() }}` includes a static asset. It works everywhere, also in styles and in other static assets.
- `parse` rejects values in styles, comments, tag names, attributes without quotes, and `style`, `srcset`, `srcdoc` and `on*`
  attributes. Use a class or a `data-` attribute instead.
- A value that starts a link can be relative or use `http`, `https` or `mailto`. Any other link becomes `#`.
- `trustedHtml(text)` turns a string into `html` without escaping. Never use it for text from a user.
- `htmlText(page)` gives the markup as a string, for example in tests.

**Template in a file.** Use the prelude directive `@asset public/index.html as indexPage(title: string)` before declarations. The path is
relative to the source file. Placeholders are the same. HTML files return `html`, and `.css` and `.js` files return `string`.
Without parentheses, as in `@asset public/app.js as appScript`, the file is a plain `string` and braces stay as they are.

**Literal content.** Use `static asset` without inputs and with `@content-type text/html`, `text/css` or `text/javascript`. It
returns `string`, or `html` if you declare `-> html` for HTML content. Except for `{{ name() }}`, all text stays as it is.

All assets are part of the binary. There are no files to deploy with it.
