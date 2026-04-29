@import std/foundation.md
@import config.md

# Flight Control Domain

Shared deterministic business rules and seed data for the native Formosa flight
control example. All flight management happens in browser memory.

## Struct: Flight

- id: int
- flightNumber: string
- origin: string
- destination: string
- departureTime: string
- arrivalTime: string
- status: string

## Struct: FlightSeedData
@derives json as flightSeedDataToJson, flightSeedDataFromJson

- nextId: int
- flights: [Flight: 6]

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
