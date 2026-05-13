const initialStore = {{{ seedJson }}};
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

function statusBadge(status) {
  const badge = document.createElement("span");
  badge.className = `status ${status}`;
  setText(badge, status.replace("_", " "));
  return badge;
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
