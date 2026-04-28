# Flight Control Configuration

Constants for the native flight control example.

## Struct: RouteIds

- index: int
- detailPage: int
- styles: int
- appScript: int
- flightsList: int
- flightsCreate: int
- flightDetail: int
- flightUpdate: int
- flightDelete: int
- flightStatus: int
- notFound: int
- methodNotAllowed: int

## Struct: HttpMethods

- get: string
- post: string
- put: string
- delete: string

## Struct: AppPaths

- index: string
- detailPage: string
- styles: string
- appScript: string
- flightsApi: string
- flightStatusSuffix: string

## Struct: ContentTypes

- html: string
- css: string
- javascript: string
- json: string
- text: string

## Struct: ResponseTexts

- notFound: string
- methodNotAllowed: string

## Struct: HttpStatusCodes

- ok: int
- created: int
- badRequest: int
- notFound: int
- methodNotAllowed: int
- conflict: int
- serverError: int

## Struct: StoreConfig

- rootDir: string
- appDir: string
- filePath: string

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
- form: string
- flightNumber: string
- origin: string
- destination: string
- departureTime: string
- arrivalTime: string
- toastRegion: string
- flightDetail: string
- statusActions: string
- detailEdit: string
- detailDelete: string

## Struct: AppConfig

- routes: RouteIds
- methods: HttpMethods
- paths: AppPaths
- contentTypes: ContentTypes
- responses: ResponseTexts
- httpStatuses: HttpStatusCodes
- store: StoreConfig
- text: AppText
- json: JsonFields
- statuses: FlightStatuses
- dom: DomIds

### Flow: flightControlConfig() -> config: AppConfig

routes = {"index": 1, "detailPage": 2, "styles": 3, "appScript": 4, "flightsList": 5, "flightsCreate": 6, "flightDetail": 7, "flightUpdate": 8, "flightDelete": 9, "flightStatus": 10, "notFound": 11, "methodNotAllowed": 12}
methods = {"get": "GET", "post": "POST", "put": "PUT", "delete": "DELETE"}
paths = {"index": "/", "detailPage": "/flight-detail.html", "styles": "/styles.css", "appScript": "/app.js", "flightsApi": "/api/flights", "flightStatusSuffix": "/status"}
contentTypes = {"html": "text/html; charset=utf-8", "css": "text/css; charset=utf-8", "javascript": "text/javascript; charset=utf-8", "json": "application/json; charset=utf-8", "text": "text/plain; charset=utf-8"}
responses = {"notFound": "Not Found\n", "methodNotAllowed": "Method Not Allowed\n"}
httpStatuses = {"ok": 200, "created": 201, "badRequest": 400, "notFound": 404, "methodNotAllowed": 405, "conflict": 409, "serverError": 500}
store = {"rootDir": ".formosa", "appDir": ".formosa/flight-control-system", "filePath": ".formosa/flight-control-system/flights.json"}
text = {"appName": "Flight Control System"}
json = {"ok": "ok", "data": "data", "error": "error", "nextId": "nextId", "flights": "flights", "id": "id", "flightNumber": "flightNumber", "origin": "origin", "destination": "destination", "departureTime": "departureTime", "arrivalTime": "arrivalTime", "status": "status"}
statuses = {"scheduled": "SCHEDULED", "delayed": "DELAYED", "departed": "DEPARTED", "inAir": "IN_AIR", "landed": "LANDED", "cancelled": "CANCELLED"}
dom = {"flightSearch": "flight-search", "statusFilter": "status-filter", "pageSize": "page-size", "refreshFlights": "refresh-flights", "openCreate": "open-create", "loading": "loading", "tableBody": "flight-table-body", "emptyState": "empty-state", "prevPage": "prev-page", "nextPage": "next-page", "pageSummary": "page-summary", "modal": "flight-modal", "form": "flight-form", "flightNumber": "flight-number", "origin": "origin", "destination": "destination", "departureTime": "departure-time", "arrivalTime": "arrival-time", "toastRegion": "toast-region", "flightDetail": "flight-detail", "statusActions": "status-actions", "detailEdit": "detail-edit", "detailDelete": "detail-delete"}
config = {"routes": routes, "methods": methods, "paths": paths, "contentTypes": contentTypes, "responses": responses, "httpStatuses": httpStatuses, "store": store, "text": text, "json": json, "statuses": statuses, "dom": dom}
