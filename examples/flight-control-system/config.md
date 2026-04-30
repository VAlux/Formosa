# Flight Control Configuration

Constants for the native flight control example.

## Struct: ContentTypes

- html: string
- json: string
- text: string

## Struct: HttpStatusCodes

- ok: int

## Struct: AppText

- appName: string

## Struct: JsonFields

- ok: string
- data: string
- error: string
- nextId: string
- flights: string
- id: string
- flightNumber: string
- origin: string
- destination: string
- departureTime: string
- arrivalTime: string
- status: string

## Struct: FlightStatuses

- scheduled: string
- delayed: string
- departed: string
- inAir: string
- landed: string
- cancelled: string

## Struct: DomIds

- flightSearch: string
- statusFilter: string
- pageSize: string
- refreshFlights: string
- openCreate: string
- loading: string
- tableBody: string
- emptyState: string
- prevPage: string
- nextPage: string
- pageSummary: string
- modal: string
- editor: string
- flightNumber: string
- origin: string
- destination: string
- departureTime: string
- arrivalTime: string
- saveDraft: string
- closeEditor: string
- toastRegion: string
- flightDetail: string
- statusActions: string
- detailEdit: string
- detailDelete: string

## Struct: AppConfig

- contentTypes: ContentTypes
- httpStatuses: HttpStatusCodes
- text: AppText
- json: JsonFields
- statuses: FlightStatuses
- dom: DomIds

### Flow: flightControlConfig() -> config: AppConfig

contentTypes = {"html": "text/html; charset=utf-8", "json": "application/json; charset=utf-8", "text": "text/plain; charset=utf-8"}
httpStatuses = {"ok": 200}
text = {"appName": "Flight Control System"}
json = {"ok": "ok", "data": "data", "error": "error", "nextId": "nextId", "flights": "flights", "id": "id", "flightNumber": "flightNumber", "origin": "origin", "destination": "destination", "departureTime": "departureTime", "arrivalTime": "arrivalTime", "status": "status"}
statuses = {"scheduled": "SCHEDULED", "delayed": "DELAYED", "departed": "DEPARTED", "inAir": "IN_AIR", "landed": "LANDED", "cancelled": "CANCELLED"}
dom = {"flightSearch": "flight-search", "statusFilter": "status-filter", "pageSize": "page-size", "refreshFlights": "refresh-flights", "openCreate": "open-create", "loading": "loading", "tableBody": "flight-table-body", "emptyState": "empty-state", "prevPage": "prev-page", "nextPage": "next-page", "pageSummary": "page-summary", "modal": "flight-modal", "editor": "flight-editor", "flightNumber": "flight-number", "origin": "origin", "destination": "destination", "departureTime": "departure-time", "arrivalTime": "arrival-time", "saveDraft": "save-draft", "closeEditor": "close-editor", "toastRegion": "toast-region", "flightDetail": "flight-detail", "statusActions": "status-actions", "detailEdit": "detail-edit", "detailDelete": "detail-delete"}
config = {"contentTypes": contentTypes, "httpStatuses": httpStatuses, "text": text, "json": json, "statuses": statuses, "dom": dom}
