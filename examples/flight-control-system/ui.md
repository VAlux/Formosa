# Flight Control UI Assets

Static, in-markdown assets for the flight control system, decomposed into
composable `StaticAsset` blocks. Each block is a literal fenced snippet; the
linker writes each one to `<binary>/web/` and the api flow inlines the
top-level composers (`renderIndexBody`, `renderDetailBody`, `renderStylesCss`,
`renderAppJs`) into the served HTML response. Composers use `${name()}`
references to assemble their content from the smaller building blocks at link
time — there is no runtime template engine; the on-disk files are fully baked.

The HTML composers are decomposed into header, toolbar, table, and editor-modal
fragments. The CSS lives as one block because its rules are interleaved by
design. The client script is decomposed into a baked-in seed, top-level
constants and state, DOM/data helpers, API wrappers, table renderer, editor,
detail panel, and the DOMContentLoaded boot wiring; `renderAppJs` composes the
pieces into a single IIFE so nothing leaks into the global scope.

### StaticAsset: appHeader() -> body: string
@content-type text/html
@path web

```html
<header class="desk-header">
  <div>
    <p class="eyebrow">Operations Desk</p>
    <h1>Flight Control System</h1>
  </div>
  <div id="toast-region" class="toast-region" aria-live="polite"></div>
</header>
```

### StaticAsset: listToolbar() -> body: string
@content-type text/html
@path web

```html
<div class="toolbar">
  <label>
    <span>Search</span>
    <input id="flight-search" type="search" placeholder="Flight, origin, destination">
  </label>
  <label>
    <span>Status</span>
    <select id="status-filter">
      <option value="">All</option>
      <option>SCHEDULED</option>
      <option>DELAYED</option>
      <option>DEPARTED</option>
      <option>IN_AIR</option>
      <option>LANDED</option>
      <option>CANCELLED</option>
    </select>
  </label>
  <label>
    <span>Rows</span>
    <select id="page-size">
      <option>5</option>
      <option>10</option>
    </select>
  </label>
  <button id="refresh-flights" type="button">Refresh</button>
  <button id="open-create" class="primary" type="button">New Flight</button>
</div>
```

### StaticAsset: listTable() -> body: string
@content-type text/html
@path web

```html
<div id="loading" class="loading hidden">Loading</div>
<div class="table-wrap">
  <table>
    <thead>
      <tr>
        <th>Flight</th>
        <th>Route</th>
        <th>Departure</th>
        <th>Status</th>
        <th></th>
      </tr>
    </thead>
    <tbody id="flight-table-body"></tbody>
  </table>
</div>
<p id="empty-state" class="empty hidden">No flights match the current filters.</p>
<div class="pagination">
  <button id="prev-page" type="button">Previous</button>
  <span id="page-summary"></span>
  <button id="next-page" type="button">Next</button>
</div>
```

### StaticAsset: editorModal() -> body: string
@content-type text/html
@path web

```html
<section id="flight-modal" class="modal hidden" aria-label="Flight editor">
  <div id="flight-editor" class="editor">
    <label><span>Flight number</span><input id="flight-number"></label>
    <label><span>Origin</span><input id="origin"></label>
    <label><span>Destination</span><input id="destination"></label>
    <label><span>Departure</span><input id="departure-time" type="datetime-local"></label>
    <label><span>Arrival</span><input id="arrival-time" type="datetime-local"></label>
    <div class="editor-actions">
      <button id="close-editor" type="button">Cancel</button>
      <button id="save-draft" class="primary" type="button">Save</button>
    </div>
  </div>
</section>
```

### StaticAsset: renderIndexBody() -> body: string
@content-type text/html
@path web

```html
<main class="app-shell" data-view="list">
  ${appHeader()}
  <section id="list-workspace" class="workspace">
    ${listToolbar()}
    ${listTable()}
  </section>
  ${editorModal()}
</main>
```

### StaticAsset: renderDetailBody() -> body: string
@content-type text/html
@path web

```html
<div class="workspace-container">
  <section id="detail-workspace" class="workspace hidden" data-view="detail">
    <button id="back-to-list" class="ghost" type="button">Back</button>
    <div id="flight-detail" class="detail-panel"></div>
    <div id="status-actions" class="status-actions"></div>
    <div class="detail-actions">
      <button id="detail-edit" type="button">Edit</button>
      <button id="detail-delete" class="danger" type="button">Delete</button>
    </div>
  </section>
</div>
```

### StaticAsset: renderStylesCss() -> body: string
@content-type text/css
@path web

```css
:root {
  color-scheme: light;
  font-family: Inter, ui-sans-serif, system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif;
  background: #f6f7f9;
  color: #18212f;
}

body {
  margin: 0;
  background: #f6f7f9;
}

button,
input,
select {
  font: inherit;
}

button {
  min-height: 36px;
  border: 1px solid #b8c0cc;
  border-radius: 6px;
  background: #ffffff;
  color: #18212f;
  cursor: pointer;
}

button.primary {
  border-color: #235789;
  background: #235789;
  color: #ffffff;
}

button.danger {
  border-color: #b42318;
  color: #b42318;
}

button.ghost {
  width: fit-content;
  padding: 0 12px;
}

.app-shell {
  max-width: 1120px;
  margin: 0 auto;
  padding: 24px;
}

.desk-header {
  display: flex;
  align-items: end;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 18px;
}

.eyebrow {
  margin: 0 0 4px;
  color: #58677c;
  font-size: 12px;
  font-weight: 700;
  text-transform: uppercase;
}

h1 {
  margin: 0;
  font-size: 28px;
  letter-spacing: 0;
}

.workspace {
  display: grid;
  gap: 14px;
}

.workspace-container {
  display: flex;
  align-items: center;
  justify-content: center;
}

.toolbar {
  display: grid;
  grid-template-columns: minmax(220px, 1fr) 160px 100px auto auto;
  gap: 10px;
  align-items: end;
}

label {
  display: grid;
  gap: 5px;
  color: #58677c;
  font-size: 12px;
  font-weight: 700;
}

input,
select {
  min-height: 36px;
  box-sizing: border-box;
  border: 1px solid #b8c0cc;
  border-radius: 6px;
  padding: 0 10px;
  color: #18212f;
  background: #ffffff;
}

.table-wrap {
  overflow-x: auto;
  border: 1px solid #d7dce3;
  border-radius: 8px;
  background: #ffffff;
}

table {
  width: 100%;
  border-collapse: collapse;
}

th,
td {
  padding: 12px;
  border-bottom: 1px solid #e5e9ef;
  text-align: left;
  white-space: nowrap;
}

th {
  color: #58677c;
  font-size: 12px;
  text-transform: uppercase;
}

tr:last-child td {
  border-bottom: 0;
}

.status {
  display: inline-flex;
  border-radius: 999px;
  padding: 3px 8px;
  font-size: 12px;
  font-weight: 700;
}

.status.SCHEDULED { background: #dbeafe; color: #1d4ed8; }
.status.DELAYED { background: #fef3c7; color: #92400e; }
.status.DEPARTED { background: #e0e7ff; color: #3730a3; }
.status.IN_AIR { background: #dcfce7; color: #166534; }
.status.LANDED { background: #e5e7eb; color: #374151; }
.status.CANCELLED { background: #fee2e2; color: #991b1b; }

.pagination,
.editor-actions,
.detail-actions,
.status-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}

.modal {
  position: fixed;
  inset: 0;
  display: grid;
  place-items: center;
  padding: 18px;
  background: rgba(24, 33, 47, 0.35);
}

.editor,
.detail-panel {
  width: min(560px, 100%);
  box-sizing: border-box;
  border: 1px solid #d7dce3;
  border-radius: 8px;
  padding: 16px;
  background: #ffffff;
}

.editor {
  display: grid;
  gap: 12px;
}

.detail-panel dl {
  display: grid;
  grid-template-columns: 120px 1fr;
  gap: 8px 14px;
  margin: 0;
}

.detail-panel dt {
  color: #58677c;
  font-weight: 700;
}

.toast-region,
.empty,
.loading {
  color: #58677c;
}

.hidden {
  display: none !important;
}

@media (max-width: 760px) {
  .app-shell {
    padding: 16px;
  }

  .desk-header,
  .toolbar {
    grid-template-columns: 1fr;
    display: grid;
  }

  th,
  td {
    padding: 10px;
  }
}
```

### StaticAsset: jsSeed() -> body: string
@content-type text/javascript
@path web

```js
const initialStore = {
  nextId: 7,
  flights: [
    { id: 1, flightNumber: "FM101", origin: "KBP", destination: "WAW", departureTime: "2031-05-10T08:30", arrivalTime: "2031-05-10T10:15", status: "SCHEDULED" },
    { id: 2, flightNumber: "FM204", origin: "LWO", destination: "PRG", departureTime: "2031-05-10T09:45", arrivalTime: "2031-05-10T11:05", status: "DELAYED" },
    { id: 3, flightNumber: "FM317", origin: "ODS", destination: "IST", departureTime: "2031-05-10T12:10", arrivalTime: "2031-05-10T14:20", status: "DEPARTED" },
    { id: 4, flightNumber: "FM428", origin: "HRK", destination: "VIE", departureTime: "2031-05-10T13:40", arrivalTime: "2031-05-10T15:10", status: "IN_AIR" },
    { id: 5, flightNumber: "FM539", origin: "DNK", destination: "BER", departureTime: "2031-05-10T15:25", arrivalTime: "2031-05-10T17:00", status: "LANDED" },
    { id: 6, flightNumber: "FM650", origin: "IFO", destination: "RIX", departureTime: "2031-05-10T18:00", arrivalTime: "2031-05-10T19:55", status: "CANCELLED" }
  ]
};
```

### StaticAsset: jsConstants() -> body: string
@content-type text/javascript
@path web

```js
const jsonFields = {
  nextId: "nextId",
  flights: "flights",
  id: "id",
  flightNumber: "flightNumber",
  origin: "origin",
  destination: "destination",
  departureTime: "departureTime",
  arrivalTime: "arrivalTime",
  status: "status"
};

const domIds = {
  search: "flight-search",
  statusFilter: "status-filter",
  pageSize: "page-size",
  refresh: "refresh-flights",
  openCreate: "open-create",
  loading: "loading",
  tableBody: "flight-table-body",
  empty: "empty-state",
  prev: "prev-page",
  next: "next-page",
  summary: "page-summary",
  modal: "flight-modal",
  number: "flight-number",
  origin: "origin",
  destination: "destination",
  departure: "departure-time",
  arrival: "arrival-time",
  save: "save-draft",
  close: "close-editor",
  list: "list-workspace",
  detailWorkspace: "detail-workspace",
  detail: "flight-detail",
  statusActions: "status-actions",
  edit: "detail-edit",
  delete: "detail-delete",
  back: "back-to-list",
  toast: "toast-region"
};

const statuses = ["SCHEDULED", "DELAYED", "DEPARTED", "IN_AIR", "LANDED", "CANCELLED"];

const state = {
  flights: Array.isArray(initialStore[jsonFields.flights]) ? initialStore[jsonFields.flights].map(cloneFlight) : [],
  selectedId: null,
  page: 1,
  pageSize: 5
};

let tableRenderRequest = 0;
```

### StaticAsset: jsHelpers() -> body: string
@content-type text/javascript
@path web

```js
function byId(id) {
  return document.getElementById(id);
}

function cloneFlight(flight) {
  return {
    [jsonFields.id]: Number(flight[jsonFields.id]),
    [jsonFields.flightNumber]: String(flight[jsonFields.flightNumber] || ""),
    [jsonFields.origin]: String(flight[jsonFields.origin] || ""),
    [jsonFields.destination]: String(flight[jsonFields.destination] || ""),
    [jsonFields.departureTime]: String(flight[jsonFields.departureTime] || ""),
    [jsonFields.arrivalTime]: String(flight[jsonFields.arrivalTime] || ""),
    [jsonFields.status]: statuses.includes(flight[jsonFields.status]) ? flight[jsonFields.status] : "SCHEDULED"
  };
}

function setText(node, value) {
  node.textContent = value == null ? "" : String(value);
}

function statusBadge(status) {
  const badge = document.createElement("span");
  badge.className = `status ${status}`;
  setText(badge, status.replace("_", " "));
  return badge;
}
```

### StaticAsset: jsApi() -> body: string
@content-type text/javascript
@path web

```js
async function fetchFlightPage() {
  const pageSize = Number(byId(domIds.pageSize).value) || 5;
  const response = await fetch("/api/filter-flights", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      flights: state.flights.map(cloneFlight),
      search: byId(domIds.search).value.trim(),
      status: byId(domIds.statusFilter).value,
      page: state.page,
      pageSize
    })
  });
  if (!response.ok) {
    throw new Error(`Flight filter failed with HTTP ${response.status}`);
  }
  const result = await response.json();
  if (result.error) {
    throw new Error(result.error);
  }
  return {
    flights: Array.isArray(result.flights) ? result.flights.map(cloneFlight) : [],
    total: Number(result.total) || 0,
    page: Number(result.page) || 1,
    pageSize: Number(result.pageSize) || pageSize,
    maxPage: Number(result.maxPage) || 1
  };
}

async function canTransition(fromStatus, toStatus) {
  const response = await fetch("/api/can-transition", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ fromStatus, toStatus })
  });
  if (!response.ok) {
    throw new Error(`Transition check failed with HTTP ${response.status}`);
  }
  const decision = await response.json();
  if (decision.error) {
    throw new Error(decision.error);
  }
  return decision.allowed === true;
}
```

### StaticAsset: jsTable() -> body: string
@content-type text/javascript
@path web

```js
async function renderTable() {
  const requestId = ++tableRenderRequest;
  const tbody = byId(domIds.tableBody);
  state.pageSize = Number(byId(domIds.pageSize).value) || 5;
  let page;
  try {
    page = await fetchFlightPage();
  } catch (error) {
    if (requestId !== tableRenderRequest) return;
    tbody.replaceChildren();
    byId(domIds.empty).classList.remove("hidden");
    setText(byId(domIds.summary), "1 / 1");
    byId(domIds.prev).disabled = true;
    byId(domIds.next).disabled = true;
    setText(byId(domIds.toast), error.message || "Flight filter failed.");
    return;
  }
  if (requestId !== tableRenderRequest) return;
  state.page = page.page;
  state.pageSize = page.pageSize;
  const pageItems = page.flights;
  tbody.replaceChildren();

  pageItems.forEach((flight) => {
    const row = document.createElement("tr");
    const number = document.createElement("td");
    const route = document.createElement("td");
    const departure = document.createElement("td");
    const status = document.createElement("td");
    const action = document.createElement("td");
    const open = document.createElement("button");

    setText(number, flight[jsonFields.flightNumber]);
    setText(route, `${flight[jsonFields.origin]} -> ${flight[jsonFields.destination]}`);
    setText(departure, flight[jsonFields.departureTime]);
    status.append(statusBadge(flight[jsonFields.status]));
    open.type = "button";
    setText(open, "Open");
    open.addEventListener("click", () => showDetail(flight[jsonFields.id]));
    action.append(open);
    row.append(number, route, departure, status, action);
    tbody.append(row);
  });

  byId(domIds.empty).classList.toggle("hidden", page.total !== 0);
  setText(byId(domIds.summary), `${state.page} / ${page.maxPage}`);
  byId(domIds.prev).disabled = state.page <= 1;
  byId(domIds.next).disabled = state.page >= page.maxPage;
}
```

### StaticAsset: jsEditor() -> body: string
@content-type text/javascript
@path web

```js
function collectDraft() {
  return {
    [jsonFields.id]: state.selectedId || nextId(),
    [jsonFields.flightNumber]: byId(domIds.number).value.trim(),
    [jsonFields.origin]: byId(domIds.origin).value.trim(),
    [jsonFields.destination]: byId(domIds.destination).value.trim(),
    [jsonFields.departureTime]: byId(domIds.departure).value,
    [jsonFields.arrivalTime]: byId(domIds.arrival).value,
    [jsonFields.status]: "SCHEDULED"
  };
}

function nextId() {
  return state.flights.reduce((max, flight) => Math.max(max, Number(flight[jsonFields.id]) || 0), 0) + 1;
}

function openEditor(flight) {
  const current = flight || {};
  state.selectedId = current[jsonFields.id] || null;
  byId(domIds.number).value = current[jsonFields.flightNumber] || "";
  byId(domIds.origin).value = current[jsonFields.origin] || "";
  byId(domIds.destination).value = current[jsonFields.destination] || "";
  byId(domIds.departure).value = current[jsonFields.departureTime] || "";
  byId(domIds.arrival).value = current[jsonFields.arrivalTime] || "";
  byId(domIds.modal).classList.remove("hidden");
}

function saveDraft() {
  const draft = collectDraft();
  if (!draft[jsonFields.flightNumber] || !draft[jsonFields.origin] || !draft[jsonFields.destination]) {
    setText(byId(domIds.toast), "Flight, origin, and destination are required.");
    return;
  }
  const existing = state.flights.find((flight) => flight[jsonFields.id] === state.selectedId);
  if (existing) {
    Object.assign(existing, draft, { [jsonFields.status]: existing[jsonFields.status] });
  } else {
    state.flights.push(draft);
  }
  byId(domIds.modal).classList.add("hidden");
  renderTable();
}
```

### StaticAsset: jsDetail() -> body: string
@content-type text/javascript
@path web

```js
function selectedFlight() {
  return state.flights.find((flight) => flight[jsonFields.id] === state.selectedId) || null;
}

function showDetail(id) {
  state.selectedId = id;
  const flight = selectedFlight();
  if (!flight) return;
  byId(domIds.list).classList.add("hidden");
  byId(domIds.detailWorkspace).classList.remove("hidden");
  renderDetail(flight);
}

function renderDetail(flight) {
  const detail = byId(domIds.detail);
  const fields = [
    ["Flight", flight[jsonFields.flightNumber]],
    ["Route", `${flight[jsonFields.origin]} -> ${flight[jsonFields.destination]}`],
    ["Departure", flight[jsonFields.departureTime]],
    ["Arrival", flight[jsonFields.arrivalTime]],
    ["Status", flight[jsonFields.status]]
  ];
  const dl = document.createElement("dl");
  fields.forEach(([label, value]) => {
    const dt = document.createElement("dt");
    const dd = document.createElement("dd");
    setText(dt, label);
    setText(dd, value);
    dl.append(dt, dd);
  });
  detail.replaceChildren(dl);
  renderStatusActions(flight);
}

function renderStatusActions(flight) {
  const actions = byId(domIds.statusActions);
  actions.replaceChildren();
  statuses
    .filter((status) => status !== flight[jsonFields.status])
    .forEach((targetStatus) => {
      const button = document.createElement("button");
      button.type = "button";
      setText(button, targetStatus.replace("_", " "));
      button.addEventListener("click", async () => {
        button.disabled = true;
        try {
          const allowed = await canTransition(flight[jsonFields.status], targetStatus);
          if (!allowed) {
            setText(byId(domIds.toast), `Cannot move ${flight[jsonFields.flightNumber]} to ${targetStatus}.`);
            return;
          }
          flight[jsonFields.status] = targetStatus;
          setText(byId(domIds.toast), `${flight[jsonFields.flightNumber]} moved to ${targetStatus}.`);
          renderDetail(flight);
          renderTable();
        } catch (error) {
          setText(byId(domIds.toast), error.message || "Transition check failed.");
        } finally {
          button.disabled = false;
        }
      });
      actions.append(button);
    });
}
```

### StaticAsset: jsBoot() -> body: string
@content-type text/javascript
@path web

```js
document.addEventListener("DOMContentLoaded", () => {
  byId(domIds.search).addEventListener("input", () => { state.page = 1; renderTable(); });
  byId(domIds.statusFilter).addEventListener("change", () => { state.page = 1; renderTable(); });
  byId(domIds.pageSize).addEventListener("change", () => { state.page = 1; renderTable(); });
  byId(domIds.refresh).addEventListener("click", renderTable);
  byId(domIds.prev).addEventListener("click", () => { state.page -= 1; renderTable(); });
  byId(domIds.next).addEventListener("click", () => { state.page += 1; renderTable(); });
  byId(domIds.openCreate).addEventListener("click", () => openEditor(null));
  byId(domIds.close).addEventListener("click", () => byId(domIds.modal).classList.add("hidden"));
  byId(domIds.save).addEventListener("click", saveDraft);
  byId(domIds.back).addEventListener("click", () => {
    byId(domIds.detailWorkspace).classList.add("hidden");
    byId(domIds.list).classList.remove("hidden");
  });
  byId(domIds.edit).addEventListener("click", () => openEditor(selectedFlight()));
  byId(domIds.delete).addEventListener("click", () => {
    state.flights = state.flights.filter((flight) => flight[jsonFields.id] !== state.selectedId);
    byId(domIds.detailWorkspace).classList.add("hidden");
    byId(domIds.list).classList.remove("hidden");
    renderTable();
  });
  renderTable();
});
```

### StaticAsset: renderAppJs() -> body: string
@content-type text/javascript
@path web

```js
(function() {
${jsSeed()}
${jsConstants()}
${jsHelpers()}
${jsApi()}
${jsTable()}
${jsEditor()}
${jsDetail()}
${jsBoot()}
})();
```
