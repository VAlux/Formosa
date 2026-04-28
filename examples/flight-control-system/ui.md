@import config.md

# Flight Control UI Assets

Generated browser assets for the native Formosa flight control system.

### renderIndexHtml(config: AppConfig) -> body: string

Return a complete HTML document for the flight list page.
Requirements:

- use semantic HTML with a `<main>` element
- link `${config.paths.styles}`
- load `${config.paths.appScript}` with `<script type="module" src="${config.paths.appScript}"></script>`
- include a compact operations-style header for a small airline flight desk
- include search input with id `${config.dom.flightSearch}`
- include status filter select with id `${config.dom.statusFilter}`
- include page size select with id `${config.dom.pageSize}`
- include refresh button with id `${config.dom.refreshFlights}`
- include create button with id `${config.dom.openCreate}`
- include loading element with id `${config.dom.loading}`
- include table body with id `${config.dom.tableBody}`
- include empty state with id `${config.dom.emptyState}`
- include pagination controls with ids `${config.dom.prevPage}`, `${config.dom.nextPage}`, and `${config.dom.pageSummary}`
- include create modal with id `${config.dom.modal}`
- include create/edit form with id `${config.dom.form}`
- form fields must have ids `${config.dom.flightNumber}`, `${config.dom.origin}`, `${config.dom.destination}`,
  `${config.dom.departureTime}`, and `${config.dom.arrivalTime}`
- keep all visible text focused on the application itself, not implementation instructions
- do not use any framework, CDN, external CSS, or external JavaScript

### renderDetailHtml(config: AppConfig) -> body: string

Return a complete HTML document for the flight detail page.
Requirements:

- use semantic HTML with a `<main>` element
- link `${config.paths.styles}`
- load `${config.paths.appScript}` with `<script type="module" src="${config.paths.appScript}"></script>`
- include a back link to `${config.paths.index}`
- include a detail container with id `${config.dom.flightDetail}`
- include status action container with id `${config.dom.statusActions}`
- include edit button with id `${config.dom.detailEdit}`
- include delete button with id `${config.dom.detailDelete}`
- include edit modal using the same ids as the list form: `${config.dom.modal}`, `${config.dom.form}`,
  `${config.dom.flightNumber}`, `${config.dom.origin}`, `${config.dom.destination}`, `${config.dom.departureTime}`,
  and `${config.dom.arrivalTime}`
- include loading element with id `${config.dom.loading}`
- keep the page useful without any frontend framework

### renderStylesCss(config: AppConfig) -> body: string

Return CSS for the flight control system.
Requirements:

- responsive layout using CSS Grid and Flexbox
- polished work-focused operations dashboard style
- avoid a one-hue palette; use neutral surfaces with distinct status colors
- define status badge styles for `${config.statuses.scheduled}`, `${config.statuses.delayed}`,
  `${config.statuses.departed}`, `${config.statuses.inAir}`, `${config.statuses.landed}`, and
  `${config.statuses.cancelled}`
- style tables, forms, modal, pagination, toolbar, loading spinner, and destructive buttons
- make the flight table usable on narrow mobile screens
- keep cards and controls at modest border radii
- ensure button text fits at mobile widths
- include `.hidden` utility class

### renderAppJsConstants(config: AppConfig) -> body: string

Return the first JavaScript fragment for the flight control browser module.
Do not include a `<script>` tag, imports, exports, markdown fences, or prose.
Requirements:

- define immutable constants named exactly `domIds`, `apiPaths`, `httpMethods`, `statusNames`, and `jsonFields`
- each constant must be a plain object literal whose values come from `config`
- `domIds` must contain every field from `config.dom`
- `apiPaths` must contain `${config.paths.flightsApi}` and `${config.paths.flightStatusSuffix}`
- `httpMethods` must contain `${config.methods.get}`, `${config.methods.post}`, `${config.methods.put}`, and
  `${config.methods.delete}`
- `statusNames` must contain `${config.statuses.scheduled}`, `${config.statuses.delayed}`,
  `${config.statuses.departed}`, `${config.statuses.inAir}`, `${config.statuses.landed}`, and
  `${config.statuses.cancelled}`
- `jsonFields` must contain `${config.json.ok}`, `${config.json.data}`, `${config.json.error}`,
  `${config.json.flights}`, `${config.json.id}`, `${config.json.flightNumber}`, `${config.json.origin}`,
  `${config.json.destination}`, `${config.json.departureTime}`, `${config.json.arrivalTime}`, and
  `${config.json.status}`

### renderAppJsUtilities(config: AppConfig) -> body: string

Return a JavaScript utility fragment that assumes `domIds`, `statusNames`, and `jsonFields` already exist.
Do not include a `<script>` tag, imports, exports, markdown fences, or prose.
Requirements:

- define `byId(id)`, `setLoading(isLoading)`, `statusBadge(status)`,
  `allowedTransitions(status)`, `collectFlightForm()`, `fillFlightForm(flight)`, `resetFlightForm()`,
  `validateFlightDraft(draft)`, `extractFlights(payload)`, and `extractFlight(payload)`
- `extractFlights(payload)` must return an array:
  if `payload[jsonFields.data]` is already an array, return it;
  otherwise, if `payload[jsonFields.data]` is an object with field `jsonFields.flights`, return that field;
  otherwise return an empty array
- never call `.forEach`, `.filter`, `.map`, or pagination logic on `payload[jsonFields.data]` directly
- `extractFlight(payload)` must return a single flight object:
  if `payload[jsonFields.data]` has `jsonFields.id`, return it;
  otherwise return `null`
- `statusBadge(status)` must return trusted static badge markup using configured status names only
- `allowedTransitions(status)` must implement the configured state machine:
  `${config.statuses.scheduled}` to `${config.statuses.delayed}`, `${config.statuses.departed}`, or
  `${config.statuses.cancelled}`;
  `${config.statuses.delayed}` to `${config.statuses.departed}` or `${config.statuses.cancelled}`;
  `${config.statuses.departed}` to `${config.statuses.inAir}`;
  `${config.statuses.inAir}` to `${config.statuses.landed}`
- `validateFlightDraft` must enforce required fields, future departure time, arrival after departure, and distinct
  origin/destination
- user-provided values must be returned as data or written with `textContent` by later fragments, not interpolated into
  unsafe HTML here

### renderAppJsApiClient(config: AppConfig) -> body: string

Return a JavaScript API client fragment that assumes `apiPaths`, `httpMethods`, `jsonFields`, `extractFlights`, and
`extractFlight` already exist.
Do not include a `<script>` tag, imports, exports, markdown fences, or prose.
Requirements:

- define `async apiRequest(path, options)`, `fetchFlights()`, `fetchFlight(id)`, `createFlight(draft)`,
  `updateFlight(id, draft)`, `deleteFlight(id)`, and `transitionFlight(id, status)`
- `apiRequest` must call `fetch`, parse JSON, throw `Error(payload[jsonFields.error])` when the envelope is not ok,
  and return the parsed envelope
- `fetchFlights()` must call `${config.paths.flightsApi}` and return `extractFlights(payload)`
- `fetchFlight(id)` must call `${config.paths.flightsApi}/{id}` and return `extractFlight(payload)`
- create/update/delete/status methods must use configured method names and paths

### renderAppJsListPage(config: AppConfig) -> body: string

Return the JavaScript fragment for the list page only.
Assume constants, utilities, and API client functions already exist.
Do not include a `<script>` tag, imports, exports, markdown fences, or prose.
Requirements:

- define list-page state in a local object named exactly `listState`
- define `initListPage()`, `loadFlights()`, `renderFlightTable()`, `renderPagination()`, `openCreateModal()`,
  `closeFlightModal()`, and `submitFlightForm(event)`
- use DOM ids only through `domIds`
- `loadFlights()` must call `fetchFlights()` and store the returned array in `listState.flights`
- table rendering must call `.filter`, `.slice`, and `.forEach` only on arrays from `listState.flights`, never on
  API envelope objects
- render flight rows with safe `textContent` for user-provided values
- include search, status filtering, pagination, refresh, create modal, frontend validation, loading spinner
- create submits `${config.methods.post} ${config.paths.flightsApi}` through `createFlight`

### renderAppJsDetailPage(config: AppConfig) -> body: string

Return the JavaScript fragment for the detail page only.
Assume constants, utilities, and API client functions already exist.
Do not include a `<script>` tag, imports, exports, markdown fences, or prose.
Requirements:

- define `initDetailPage()`, `loadFlightDetail()`, `renderFlightDetail(flight)`, `renderStatusActions(flight)`,
  `openEditModal(flight)`, `submitDetailEdit(event)`, and `deleteCurrentFlight()`
- read the numeric `id` query parameter
- fetch `${config.paths.flightsApi}/{id}` through `fetchFlight`
- render flight fields with `textContent`
- status transition buttons must be shown from `allowedTransitions(flight[jsonFields.status])`
- status changes must call `transitionFlight(id, status)`
- edit must call `updateFlight(id, draft)`
- delete must call `deleteFlight(id)` only after confirmation
- confirm destructive status changes such as `${config.statuses.cancelled}`

### renderAppJsBootstrap(config: AppConfig) -> body: string

Return the final JavaScript bootstrap fragment.
Assume every previous fragment already exists.
Do not include a `<script>` tag, imports, exports, markdown fences, or prose.
Requirements:

- add exactly one `DOMContentLoaded` listener
- if the list table body `${config.dom.tableBody}` exists, call `initListPage()`
- otherwise, if the detail container `${config.dom.flightDetail}` exists, call `initDetailPage()`
