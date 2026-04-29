@import std/foundation.md
@import config.md

# Flight Control Domain

Shared deterministic business rules and seed data for the native Formosa flight
control example. All flight management happens in browser memory.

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

### seedFlightsJson(config: AppConfig) -> body: string

Return the initial JSON document embedded into the browser module.
The JSON must be compact and valid.
Requirements:

- generated C must not use unescaped literal percent signs in printf-style format strings; write `%%` for every
  literal percent sign, or avoid printf-style formatting APIs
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
