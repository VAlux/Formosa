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

## Struct: TransitionRequest
@derives json as transitionRequestToJson, transitionRequestFromJson

- fromStatus: string
- toStatus: string

## Struct: TransitionDecision
@derives json as transitionDecisionToJson, transitionDecisionFromJson

- allowed: bool
- error: string

### canTransition(statuses: FlightStatuses, fromStatus: string, toStatus: string) -> result: bool

Returns true only for valid flight lifecycle transitions:

- scheduled flights may become delayed, departed, or cancelled.
- delayed flights may become departed or cancelled.
- departed flights may become in air.
- in-air flights may become landed.
- landed and cancelled flights are terminal and cannot transition further.

Use hash-table like approach to encode this state machine, the asymptotics must be O(1)

Returns false for every other source and target status combination, including transitions to the same status and
unknown status strings.

#### Tests

##### Transition policy

statuses = {"scheduled": "SCHEDULED", "delayed": "DELAYED", "departed": "DEPARTED", "inAir": "IN_AIR", "landed": "LANDED", "cancelled": "CANCELLED"}
expect canTransition(statuses, "SCHEDULED", "DELAYED") == true
expect canTransition(statuses, "SCHEDULED", "DEPARTED") == true
expect canTransition(statuses, "SCHEDULED", "CANCELLED") == true
expect canTransition(statuses, "DELAYED", "DEPARTED") == true
expect canTransition(statuses, "DELAYED", "CANCELLED") == true
expect canTransition(statuses, "DEPARTED", "IN_AIR") == true
expect canTransition(statuses, "IN_AIR", "LANDED") == true
expect canTransition(statuses, "SCHEDULED", "LANDED") == false
expect canTransition(statuses, "DEPARTED", "CANCELLED") == false
expect canTransition(statuses, "LANDED", "SCHEDULED") == false
expect canTransition(statuses, "CANCELLED", "SCHEDULED") == false
expect canTransition(statuses, "SCHEDULED", "SCHEDULED") == false
expect canTransition(statuses, "BOARDING", "DEPARTED") == false
