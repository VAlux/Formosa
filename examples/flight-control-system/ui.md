@import config.md

# Flight Control UI Assets

Generated browser assets for the native Formosa flight control system.

### renderIndexBody(config: AppConfig) -> body: string

Return the flight list workspace HTML fragment for the self-contained app.
Requirements:

- generated C must not use unescaped literal percent signs in printf-style format strings; write `%%` for every literal percent sign, or avoid printf-style formatting APIs
- use semantic HTML with a `<main>` element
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
- include the single shared create/edit editor panel with id `${config.dom.modal}`
- do not render a `<form>` element anywhere on the page
- include a non-form editor container with id `${config.dom.editor}`
- editor fields must have ids `${config.dom.flightNumber}`, `${config.dom.origin}`, `${config.dom.destination}`,
  `${config.dom.departureTime}`, and `${config.dom.arrivalTime}`
- include editor action buttons with ids `${config.dom.saveDraft}` and `${config.dom.closeEditor}`
- create/edit actions must be ordinary button clicks, never native form submit behavior
- include controls that can reveal the detail workspace without navigating away from the document
- keep all visible text focused on the application itself, not implementation instructions
- do not use any framework, CDN, external CSS, or external JavaScript

### renderDetailBody(config: AppConfig) -> body: string

Return the flight detail workspace HTML fragment for the same self-contained document.
Requirements:

- generated C must not use unescaped literal percent signs in printf-style format strings; write `%%` for every literal percent sign, or avoid printf-style formatting APIs
- use semantic HTML with a section or main-compatible region
- include a back button that returns focus to the list workspace without navigation
- include a detail container with id `${config.dom.flightDetail}`
- include status action container with id `${config.dom.statusActions}`
- include edit button with id `${config.dom.detailEdit}`
- include delete button with id `${config.dom.detailDelete}`
- do not duplicate the shared editor modal or any ids from the list workspace; detail editing must reuse the single
  editor panel with id `${config.dom.modal}` that is already present in the document
- do not render a `<form>` element and do not rely on native submit behavior
- do not duplicate the loading element with id `${config.dom.loading}`
- keep the page useful without any frontend framework

### renderStylesCss(config: AppConfig) -> body: string

Return CSS for the flight control system.
Requirements:

- generated C must not use unescaped literal percent signs in printf-style format strings; CSS percentage values like `100%`, `50%`, and `0%` must be emitted as `100%%`, `50%%`, and `0%%` inside any C format string, or the code must avoid printf-style formatting APIs
- responsive layout using CSS Grid and Flexbox
- polished work-focused operations dashboard style
- avoid a one-hue palette; use neutral surfaces with distinct status colors
- define status badge styles for `${config.statuses.scheduled}`, `${config.statuses.delayed}`,
  `${config.statuses.departed}`, `${config.statuses.inAir}`, `${config.statuses.landed}`, and
  `${config.statuses.cancelled}`
- style tables, input groups, non-form editor panels, modal, pagination, toolbar, loading spinner, and destructive buttons
- make the flight table usable on narrow mobile screens
- keep cards and controls at modest border radii
- ensure button text fits at mobile widths
- include `.hidden` utility class

### renderAppJsConstants(config: AppConfig) -> body: string

Return the first JavaScript fragment for the flight control browser module.
Do not include a `<script>` tag, imports, exports, markdown fences, or prose.
Requirements:

- generated C must not use unescaped literal percent signs in printf-style format strings; write `%%` for every literal percent sign, or avoid printf-style formatting APIs
- define immutable constants named exactly `domIds`, `statusNames`, and `jsonFields`
- each constant must be a plain object literal whose values come from `config`
- `domIds` must contain every field from `config.dom`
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

- generated C must not use unescaped literal percent signs in printf-style format strings; write `%%` for every literal percent sign, or avoid printf-style formatting APIs
- define `byId(id)`, `setLoading(isLoading)`, `showToast(message)`, `statusBadge(status)`,
  `allowedTransitions(status)`, `collectFlightDraft()`, `fillFlightEditor(flight)`, `resetFlightEditor()`,
  `validateFlightDraft(draft)`, `cloneFlight(flight)`, and `nextLocalId(flights)`
- `statusBadge(status)` must return trusted static badge markup using configured status names only
- `allowedTransitions(status)` must implement the configured state machine:
  `${config.statuses.scheduled}` to `${config.statuses.delayed}`, `${config.statuses.departed}`, or
  `${config.statuses.cancelled}`;
  `${config.statuses.delayed}` to `${config.statuses.departed}` or `${config.statuses.cancelled}`;
  `${config.statuses.departed}` to `${config.statuses.inAir}`;
  `${config.statuses.inAir}` to `${config.statuses.landed}`
- `validateFlightDraft` must enforce required fields, future departure time, arrival after departure, and distinct
  origin/destination
- `nextLocalId(flights)` must scan the local array and return one greater than the largest existing numeric id
- user-provided values must be returned as data or written with `textContent` by later fragments, not interpolated into
  unsafe HTML here

### renderAppJsListPage(config: AppConfig) -> body: string

Return the JavaScript fragment for the list page only.
Assume constants, utilities, and `appState` already exist.
Do not include a `<script>` tag, imports, exports, markdown fences, or prose.
Requirements:

- generated C must not use unescaped literal percent signs in printf-style format strings; write `%%` for every literal percent sign, or avoid printf-style formatting APIs
- define list-page state in a local object named exactly `listState`
- define `initListPage()`, `loadFlights()`, `renderFlightTable()`, `renderPagination()`, `openCreateEditor()`,
  `closeFlightEditor()`, and `saveFlightDraft()`
- use DOM ids only through `domIds`
- `loadFlights()` must copy `appState.flights` into `listState.flights` synchronously with no promise and no network
- all create/edit/delete/status actions must mutate only `appState`, `listState.flights`, and the DOM
- do not call `fetch`, `XMLHttpRequest`, `createFlight`, `updateFlight`, `deleteFlight`, `transitionFlight`, or any HTTP API
- do not register `submit` event listeners and do not call `event.preventDefault()` for form submission
- table rendering must call `.filter`, `.slice`, and `.forEach` only on arrays from `listState.flights`, never on
  API envelope objects
- render flight rows with safe `textContent` for user-provided values
- include search, status filtering, pagination, refresh, create modal, frontend validation, loading spinner
- create uses the editor values to append a new local flight with a local id and status `${config.statuses.scheduled}`
- edit updates the selected local flight object and re-renders the table
- delete removes the selected local flight only after confirmation
- status actions update the selected local flight status only when `allowedTransitions` permits it
- selecting or opening a flight must set `appState.selectedFlightId`, call the detail render functions, and reveal the
  detail workspace without changing `window.location`

### renderAppJsDetailPanel(config: AppConfig) -> body: string

Return the JavaScript fragment for the in-page detail panel.
Assume constants, utilities, and `appState` already exist.
Do not include a `<script>` tag, imports, exports, markdown fences, or prose.
Requirements:

- generated C must not use unescaped literal percent signs in printf-style format strings; write `%%` for every literal percent sign, or avoid printf-style formatting APIs
- define `initDetailPanel()`, `selectedFlight()`, `renderFlightDetail(flight)`, `renderStatusActions(flight)`,
  `openEditEditor(flight)`, `saveDetailEdit()`, and `deleteCurrentFlight()`
- do not read query parameters and do not navigate
- all edit/delete/status actions must mutate only `appState`, list state if present, and the DOM
- do not call `fetch`, `XMLHttpRequest`, `updateFlight`, `deleteFlight`, `transitionFlight`, or any HTTP API
- do not register `submit` event listeners and do not rely on native form submission
- render flight fields with `textContent`
- status transition buttons must be shown from `allowedTransitions(flight[jsonFields.status])`
- status changes must update the local current flight object and re-render the detail view
- edit must update the local current flight object from editor values and re-render the detail view
- delete must clear the local current flight and reveal the list workspace only after confirmation
- confirm destructive status changes such as `${config.statuses.cancelled}`

### renderAppJsBootstrap(config: AppConfig) -> body: string

Return the final JavaScript bootstrap fragment.
Assume every previous fragment already exists.
Do not include a `<script>` tag, imports, exports, markdown fences, or prose.
Requirements:

- generated C must not use unescaped literal percent signs in printf-style format strings; write `%%` for every literal percent sign, or avoid printf-style formatting APIs
- add exactly one `DOMContentLoaded` listener
- call `initListPage()` when the list table body `${config.dom.tableBody}` exists
- call `initDetailPanel()` when the detail container `${config.dom.flightDetail}` exists
- perform no fetch, no browser navigation, and no form submission setup
