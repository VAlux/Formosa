@import std/foundation.md
@import std/runtime/http.md

# HTTP Todo

Minimal HTTP todo example with a small route surface.

This version is fully self-contained. Formosa serves one HTML document and one browser
JavaScript module. The HTML already contains the todo UI, and the JavaScript only handles
in-page state and DOM updates.

Routes:
- `GET /` returns the page shell HTML.
- `GET /app.js` returns the browser bootstrap script.
- other `GET` requests return `404`
- non-`GET` requests return `405`

Route ids used by the helpers below:
- `1` = page shell
- `2` = app script
- `3` = not found
- `4` = method not allowed

## Shared Todo DOM Structure

Both generation blocks below must use this exact DOM structure:
- include exactly one text input with id `task-input`
- include exactly one plain button with id `task-add`
- include exactly one paragraph with id `task-summary`
- include exactly one paragraph with id `empty-state`
- include exactly one empty list container with id `task-list`

### renderTodoShell() -> body: string
Return a complete HTML document for a minimal browser todo page.
Requirements:
- use a calm note-card look rather than a generic admin dashboard
- use a soft paper-like palette with a light background, a slightly warmer card surface, and one muted accent color
- include a top-level `<main>` element with one short sentence explaining that Formosa serves both the page and the browser script
- include the todo UI directly in the HTML instead of leaving an empty mount slot
- include a small heading for the todo panel and a short helper sentence near the input
- use the shared todo DOM structure defined above exactly as written
- include inline CSS in a `<style>` tag
- define a few CSS variables for colors and spacing
- style the page background, main card, input row, button, summary text, empty state, and task list so the page feels polished rather than bare
- include subtle details such as rounded corners, soft shadows, consistent spacing, and a visible hover state for buttons
- include CSS rules for `.task-row`, `.task-title`, and `.task-delete` so dynamically added tasks inherit the same look
- include a short footer note saying task state lives in the page while it is open
- load `/app.js` with `<script type='module' src='/app.js'></script>`

#### Tests

##### shell is not empty
expect renderTodoShell() != ""

### renderTodoAppEntry() -> body: string
Return the browser entry module for the todo app.
This is the simple javascript that runs in the browser.
Do not include anything except the javascript module.
Requirements:
- work only with the DOM that already exists on the page and with in-memory task state declared inside the module
- assume the HTML uses the shared todo DOM structure defined above and query those exact ids with `document.getElementById(...)`
- initialize a small in-memory array of starter tasks directly inside the module
- represent each task as an object with exactly `id`, `title`, and `completed`
- render tasks into the element with id `task-list`
- render each task as one list item with class `task-row`, a readable title element with class `task-title`, and a delete button with class `task-delete`
- update a readable summary in the element with id `task-summary`
- show or hide the element with id `empty-state`
- wire the button with id `task-add` to add a new task from the input with id `task-input`
- wire the input with id `task-input` so pressing Enter adds a new task without using a `<form>`
- update the list immediately in the DOM after add, toggle, and delete actions
- wire checkbox toggles to mark tasks complete or incomplete
- wire delete buttons to remove tasks
- visually distinguish completed tasks in a simple readable way, such as muted text or a line-through title
- use `task.title` for visible text, not `task.text`
- keep the script framework-free and readable

#### Tests

##### script is not empty
expect renderTodoAppEntry() != ""

### Flow: isGetMethod(method: string) -> result: bool
result = eqString(method, "GET")

#### Tests

##### matches GET
expect isGetMethod(method="GET")

##### rejects POST
expect isGetMethod(method="POST") == false

### Flow: getRouteId(path: string) -> routeId: int
routeId =
  path match
    case "/": 1
    case "/app.js": 2
    default: 3

#### Tests

##### shell route
expect getRouteId(path="/") == 1

##### script route
expect getRouteId(path="/app.js") == 2

##### missing route
expect getRouteId(path="/missing") == 3

### Flow: routeId(method: string, path: string) -> result: int
getRoute = getRouteId(path)
result =
  method match
    case "GET": getRoute
    default: 4

#### Tests

##### keeps GET route ids
expect routeId(method="GET", path="/app.js") == 2

##### rejects non GET methods
expect routeId(method="PUT", path="/") == 4

### Flow: responseStatus(routeId: int) -> status: int
status =
  routeId match
    case 1: 200
    case 2: 200
    case 3: 404
    default: 405

#### Tests

##### ok response
expect responseStatus(routeId=2) == 200

##### missing response
expect responseStatus(routeId=3) == 404

##### wrong method response
expect responseStatus(routeId=4) == 405

### Flow: responseContentType(routeId: int) -> contentType: string
contentType =
  routeId match
    case 1: "text/html; charset=utf-8"
    case 2: "text/javascript; charset=utf-8"
    default: "text/plain; charset=utf-8"

#### Tests

##### shell type
expect eqString(responseContentType(routeId=1), "text/html; charset=utf-8")

##### script type
expect eqString(responseContentType(routeId=2), "text/javascript; charset=utf-8")

##### fallback text type
expect eqString(responseContentType(routeId=4), "text/plain; charset=utf-8")

### Flow: responseBody(routeId: int) -> body: string
body =
  routeId match
    case 1: renderTodoShell()
    case 2: renderTodoAppEntry()
    case 3: "Not Found\n"
    default: "Method Not Allowed\n"

#### Tests

##### not found body
expect eqString(responseBody(routeId=3), "Not Found\n")

##### method body
expect eqString(responseBody(routeId=4), "Method Not Allowed\n")

### Flow: Main(port: int) -> unit
@effects http.listen, http.accept, http.read, http.write, http.close
server = httpListen(port)
while true:
  conn = httpAccept(server)
  method = httpMethod(conn)
  path = httpPath(conn)
  selectedRoute = routeId(method, path)
  status = responseStatus(selectedRoute)
  contentType = responseContentType(selectedRoute)
  body = responseBody(selectedRoute)
  _ = httpSend(conn, status, contentType, body)
  _ = httpClose(conn)
