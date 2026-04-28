@import std/foundation.md
@import config.md

# Flight Control Domain

Shared types, deterministic business rules, and JSON transformation blocks for
the native Formosa flight control example.

## Struct: HttpRoute

- routeId: int
- flightId: int

## Struct: ApiResult

- status: int
- body: string
- storeJson: string
- shouldWrite: bool

## Struct: HttpResponse

- status: int
- contentType: string
- body: string

### Flow: isScheduled(statuses: FlightStatuses, status: string) -> result: bool

result = eqString(status, statuses.scheduled)

### Flow: isDelayed(statuses: FlightStatuses, status: string) -> result: bool

result = eqString(status, statuses.delayed)

### Flow: isTerminalStatus(statuses: FlightStatuses, status: string) -> result: bool

result = eqString(status, statuses.cancelled) or eqString(status, statuses.landed)

### Flow: canUpdateStatus(statuses: FlightStatuses, status: string) -> result: bool

result = isScheduled(statuses, status) or isDelayed(statuses, status)

### Flow: canDeleteStatus(statuses: FlightStatuses, status: string) -> result: bool

result = isScheduled(statuses, status)

### Flow: canTransition(statuses: FlightStatuses, fromStatus: string, toStatus: string) -> result: bool

fromScheduled = eqString(fromStatus, statuses.scheduled)
fromDelayed = eqString(fromStatus, statuses.delayed)
fromDeparted = eqString(fromStatus, statuses.departed)
fromInAir = eqString(fromStatus, statuses.inAir)
toDelayed = eqString(toStatus, statuses.delayed)
toDeparted = eqString(toStatus, statuses.departed)
toCancelled = eqString(toStatus, statuses.cancelled)
toInAir = eqString(toStatus, statuses.inAir)
toLanded = eqString(toStatus, statuses.landed)
scheduledTarget = toDelayed or toDeparted or toCancelled
delayedTarget = toDeparted or toCancelled
result = if fromScheduled then scheduledTarget else if fromDelayed then delayedTarget else if fromDeparted then toInAir else if fromInAir then toLanded else false

### parseRoute(config: AppConfig, method: string, path: string) -> route: HttpRoute

Classify an HTTP request for the flight control app.
Return `flightId = 0` when the route does not identify one flight.

Route ids:

- `${config.routes.index}` means `${config.methods.get} ${config.paths.index}`
- `${config.routes.detailPage}` means `${config.methods.get} ${config.paths.detailPage}`
- `${config.routes.styles}` means `${config.methods.get} ${config.paths.styles}`
- `${config.routes.appScript}` means `${config.methods.get} ${config.paths.appScript}`
- `${config.routes.flightsList}` means `${config.methods.get} ${config.paths.flightsApi}`
- `${config.routes.flightsCreate}` means `${config.methods.post} ${config.paths.flightsApi}`
- `${config.routes.flightDetail}` means `${config.methods.get} ${config.paths.flightsApi}/{id}`
- `${config.routes.flightUpdate}` means `${config.methods.put} ${config.paths.flightsApi}/{id}`
- `${config.routes.flightDelete}` means `${config.methods.delete} ${config.paths.flightsApi}/{id}`
- `${config.routes.flightStatus}` means `${config.methods.post} ${config.paths.flightsApi}/{id}${config.paths.flightStatusSuffix}`
- `${config.routes.notFound}` means not found
- `${config.routes.methodNotAllowed}` means method not allowed for a known path

Requirements:

- use only the methods, paths, and route ids from `config`
- parse positive decimal ids from `${config.paths.flightsApi}/{id}` and
  `${config.paths.flightsApi}/{id}${config.paths.flightStatusSuffix}`
- parse ids manually by iterating over ASCII digit characters and accumulating `id = id * 10 + digit`
- do not call `strtol`, `atoi`, `sscanf`, `atol`, or any function from `<stdlib.h>`
- do not emit any `#include` directives; only the generated function body is allowed
- reject paths whose id segment is missing, non-numeric, or contains extra path segments
- classify known paths with unsupported methods as route id `${config.routes.methodNotAllowed}`
- classify unknown paths as route id `${config.routes.notFound}`

### seedFlightsJson(config: AppConfig) -> body: string

Return the initial persisted JSON document for the flight control system.
The JSON must be compact and valid.
Requirements:

- return an object with `${config.json.nextId}` and `${config.json.flights}`
- include at least six flights
- every flight has `${config.json.id}`, `${config.json.flightNumber}`, `${config.json.origin}`,
  `${config.json.destination}`, `${config.json.departureTime}`, `${config.json.arrivalTime}`, and
  `${config.json.status}`
- use future-looking ISO-like local timestamps, for example `2031-05-10T08:30`
- use status strings from `config.statuses`: `${config.statuses.scheduled}`, `${config.statuses.delayed}`,
  `${config.statuses.departed}`, `${config.statuses.inAir}`, `${config.statuses.landed}`,
  `${config.statuses.cancelled}`
- include several statuses so the UI can show badges and available transitions
- keep flight numbers unique

### handleApi(config: AppConfig, route: HttpRoute, requestBody: string, storeJson: string) -> result: ApiResult

Handle the JSON API for the flight control system.

Inputs:

- `route.routeId` and `route.flightId` come from `parseRoute`
- `requestBody` is the raw HTTP request body
- `storeJson` is the full persisted store document
- all route ids, status strings, response status codes, JSON field names, and envelope shapes must be consistent with
  `config`

Requirements:

- Preserve the store when `route.routeId` is not an API route or when a request fails.
- For route `${config.routes.flightsList}`, return `${config.httpStatuses.ok}` with all flights from the store.
- For route `${config.routes.flightsCreate}`, parse the request JSON and create a flight.
- For route `${config.routes.flightDetail}`, return one flight by id or `${config.httpStatuses.notFound}`.
- For route `${config.routes.flightUpdate}`, parse request JSON and update the flight only when its current status is
  `${config.statuses.scheduled}` or `${config.statuses.delayed}`.
- For route `${config.routes.flightDelete}`, delete the flight only when its current status is
  `${config.statuses.scheduled}`.
- For route `${config.routes.flightStatus}`, parse a JSON body containing `${config.json.status}` and apply only allowed
  transitions:
  `${config.statuses.scheduled}` to `${config.statuses.delayed}`, `${config.statuses.departed}`, or
  `${config.statuses.cancelled}`;
  `${config.statuses.delayed}` to `${config.statuses.departed}` or `${config.statuses.cancelled}`;
  `${config.statuses.departed}` to `${config.statuses.inAir}`;
  `${config.statuses.inAir}` to `${config.statuses.landed}`.
- Validate creates and updates:
  departure time must not be before current local date-time when the generated C runs;
  arrival time must be after departure time;
  origin and destination must differ;
  flight number must be non-empty and unique across flights.
- Return JSON envelopes using config field names: `${config.json.ok}=true` plus `${config.json.data}` on success, and
  `${config.json.ok}=false` plus `${config.json.error}` on failure.
- Use status `${config.httpStatuses.created}` for successful creation, `${config.httpStatuses.ok}` for other
  successful operations, `${config.httpStatuses.badRequest}` for validation errors,
  `${config.httpStatuses.notFound}` for missing flights, `${config.httpStatuses.methodNotAllowed}` for method errors,
  and `${config.httpStatuses.conflict}` for conflicts such as duplicate flight numbers or disallowed state changes.
- When a mutation succeeds, set `shouldWrite = true` and put the complete updated store in `storeJson`.
- When no mutation succeeds, set `shouldWrite = false` and return the original `storeJson`.
