@import std/foundation.md
@import std/runtime/http.md

# HTTP Dashboard

Small multi-route HTTP app that pushes UI rendering into LLM blocks.

This version keeps the server logic in flows, but every browser asset or HTML fragment
is rendered by its own block so it can be crystallized, regenerated, and edited independently.
The browser assembles the page by fetching fragment endpoints, which avoids one giant HTML string
and makes the composition granular at the route level.

Routes:
- `GET /` returns the page shell HTML.
- `GET /app.js` returns the browser bootstrap script.
- `GET /fragments/hero` returns the landing fragment.
- `GET /fragments/status` returns the status card fragment.
- `GET /fragments/features` returns the features card fragment.
- `GET /fragments/interaction` returns the interactive card fragment.
- `GET /api/health` returns a small JSON payload.
- `GET /api/features` returns JSON listing the fragment routes.
- other `GET` requests return `404`
- non-`GET` requests return `405`

Route ids used by the helpers below:
- `1` = page shell
- `2` = app script
- `3` = hero fragment
- `4` = status fragment
- `5` = features fragment
- `6` = interaction fragment
- `7` = health JSON
- `8` = features JSON
- `9` = not found
- `10` = method not allowed

### renderShell() -> body: string
Return a complete HTML document for a dashboard page.
Requirements:
- use a warm editorial visual style rather than a generic app shell
- include a top-level `<main>` container with a short intro that explains the page is assembled from Formosa-rendered fragments
- include empty containers with ids `hero-slot`, `status-slot`, `features-slot`, and `interaction-slot`
- include a small footer note mentioning that each fragment comes from its own route
- load `/app.js` with `<script type='module' src='/app.js'></script>`
- keep the markup self-contained, with inline CSS in a `<style>` tag

#### Tests

##### shell is not empty
expect renderShell() != ""

### renderAppScript() -> body: string
Return browser-side JavaScript for the dashboard.
Requirements:
- fetch `/fragments/hero`, `/fragments/status`, `/fragments/features`, and `/fragments/interaction`
- inject each response into the matching slot id: `hero-slot`, `status-slot`, `features-slot`, `interaction-slot`
- fetch `/api/health` and place a readable summary into the element with id `status-copy`
- fetch `/api/features`, parse the `items` array, and render one `<li>` per route into the element with id `feature-list`
- after fragment insertion, wire up a button with id `counter-btn` so each click increments its label
- update an element with id `clock` once per second using the browser clock
- keep the script framework-free and readable

#### Tests

##### script is not empty
expect renderAppScript() != ""

### renderHeroFragment() -> body: string
Return an HTML fragment for the hero section.
Requirements:
- wrap the fragment in a single `<section>`
- include a small badge mentioning `LLM blocks`
- include a strong headline about composing one page from independently generated pieces
- include one short paragraph describing why fragment routes are useful for granular regeneration

#### Tests

##### hero is not empty
expect renderHeroFragment() != ""

### renderStatusFragment() -> body: string
Return an HTML fragment for the runtime status card.
Requirements:
- wrap the fragment in a single `<article>`
- include a heading like `Runtime status`
- include a paragraph with id `status-copy` containing a loading message
- include a paragraph with id `clock` containing a loading message

#### Tests

##### status fragment is not empty
expect renderStatusFragment() != ""

### renderFeaturesFragment() -> body: string
Return an HTML fragment for the route list card.
Requirements:
- wrap the fragment in a single `<article>`
- include a heading like `Available fragment routes`
- include a short explanation that the list is hydrated from `/api/features`
- include an empty or placeholder `<ul>` with id `feature-list`

#### Tests

##### features fragment is not empty
expect renderFeaturesFragment() != ""

### renderInteractionFragment() -> body: string
Return an HTML fragment for a small interactive panel.
Requirements:
- wrap the fragment in a single `<article>`
- include a heading like `Client-side interaction`
- include one short paragraph explaining the button is wired after the fragment is loaded
- include a button with id `counter-btn` and a starting label like `Clicked 0 times`

#### Tests

##### interaction fragment is not empty
expect renderInteractionFragment() != ""

### Flow: isGetMethod(method: string) -> result: bool
result = eqString(method, "GET")

#### Tests

##### matches GET
expect isGetMethod(method="GET")

##### rejects POST
expect isGetMethod(method="POST") == false

### Flow: getRouteId(path: string) -> routeId: int
isRoot = eqString(path, "/")
isScript = eqString(path, "/app.js")
isHero = eqString(path, "/fragments/hero")
isStatus = eqString(path, "/fragments/status")
isFeatures = eqString(path, "/fragments/features")
isInteraction = eqString(path, "/fragments/interaction")
isHealth = eqString(path, "/api/health")
isFeatureApi = eqString(path, "/api/features")
routeId = if isRoot then 1 else if isScript then 2 else if isHero then 3 else if isStatus then 4 else if isFeatures then 5 else if isInteraction then 6 else if isHealth then 7 else if isFeatureApi then 8 else 9

#### Tests

##### shell route
expect getRouteId(path="/") == 1

##### script route
expect getRouteId(path="/app.js") == 2

##### fragment route
expect getRouteId(path="/fragments/features") == 5

##### api route
expect getRouteId(path="/api/health") == 7

##### missing route
expect getRouteId(path="/missing") == 9

### Flow: routeId(method: string, path: string) -> result: int
isGet = isGetMethod(method)
getRoute = getRouteId(path)
result = if isGet then getRoute else 10

#### Tests

##### keeps GET route ids
expect routeId(method="GET", path="/fragments/status") == 4

##### rejects non GET methods
expect routeId(method="POST", path="/") == 10

### Flow: responseStatus(routeId: int) -> status: int
isOk = lt(routeId, 9)
status = if isOk then 200 else if eq(routeId, 9) then 404 else 405

#### Tests

##### ok response
expect responseStatus(routeId=3) == 200

##### missing response
expect responseStatus(routeId=9) == 404

##### wrong method response
expect responseStatus(routeId=10) == 405

### Flow: responseContentType(routeId: int) -> contentType: string
isScript = eq(routeId, 2)
isHtml = eq(routeId, 1) or eq(routeId, 3) or eq(routeId, 4) or eq(routeId, 5) or eq(routeId, 6)
isJson = eq(routeId, 7) or eq(routeId, 8)
contentType = if isScript then "text/javascript; charset=utf-8" else if isHtml then "text/html; charset=utf-8" else if isJson then "application/json; charset=utf-8" else "text/plain; charset=utf-8"

#### Tests

##### shell type
expect eqString(responseContentType(routeId=1), "text/html; charset=utf-8")

##### script type
expect eqString(responseContentType(routeId=2), "text/javascript; charset=utf-8")

##### fragment type
expect eqString(responseContentType(routeId=6), "text/html; charset=utf-8")

##### json type
expect eqString(responseContentType(routeId=8), "application/json; charset=utf-8")

##### fallback text type
expect eqString(responseContentType(routeId=10), "text/plain; charset=utf-8")

### Flow: healthJson() -> body: string
body = "{\"name\":\"formosa-http-dashboard\",\"status\":\"ok\",\"transport\":\"blocking-posix\",\"composition\":\"fragment-routes\",\"rendering\":\"llm-blocks\"}\n"

#### Tests

##### health json is not empty
expect isEmptyString(healthJson()) == false

### Flow: featuresJson() -> body: string
body = "{\"items\":[{\"name\":\"hero fragment\",\"path\":\"/fragments/hero\"},{\"name\":\"status fragment\",\"path\":\"/fragments/status\"},{\"name\":\"features fragment\",\"path\":\"/fragments/features\"},{\"name\":\"interaction fragment\",\"path\":\"/fragments/interaction\"}]}\n"

#### Tests

##### features json is not empty
expect isEmptyString(featuresJson()) == false

### Flow: responseBody(routeId: int) -> body: string
body = if eq(routeId, 1) then renderShell() else if eq(routeId, 2) then renderAppScript() else if eq(routeId, 3) then renderHeroFragment() else if eq(routeId, 4) then renderStatusFragment() else if eq(routeId, 5) then renderFeaturesFragment() else if eq(routeId, 6) then renderInteractionFragment() else if eq(routeId, 7) then healthJson() else if eq(routeId, 8) then featuresJson() else if eq(routeId, 9) then "Not Found\n" else "Method Not Allowed\n"

#### Tests

##### not found body
expect eqString(responseBody(routeId=9), "Not Found\n")

##### method body
expect eqString(responseBody(routeId=10), "Method Not Allowed\n")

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
