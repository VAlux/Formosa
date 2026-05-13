@import std/foundation.md
@import config.md

# Flight Control Domain

Shared deterministic business rules and seed data for the native Formosa flight
control example. Flight records stay in browser memory, while backend blocks
handle policy checks and table filtering.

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

### filterFlightsJson(requestBody: string) -> body: string

Parses `requestBody` as JSON with this shape:

`{"flights":[{"id":1,"flightNumber":"FM101","origin":"KBP","destination":"WAW","departureTime":"2031-05-10T08:30","arrivalTime":"2031-05-10T10:15","status":"SCHEDULED"}],"search":"","status":"","page":1,"pageSize":5}`

Return minified JSON with fields in this exact order:

`{"flights":[...],"total":0,"page":1,"pageSize":5,"maxPage":1,"error":""}`

Filtering rules:

- Match `search` case-insensitively against `flightNumber`, `origin`, and `destination`.
- Use simple substring matching only; do not infer city names from airport codes.
- Empty `search` matches all flights.
- Empty `status` matches all statuses.
- Non-empty `status` matches flights whose `status` exactly equals it.
- Apply pagination after filtering.
- Clamp `page` into the valid page range.
- Use `pageSize` as a positive integer; if it is less than 1, use `5`.
- `maxPage` is at least `1`.
- Preserve matching flights in their original order and preserve all flight fields in the same field order shown above.
- For malformed JSON or a missing `flights` array, return `{"flights":[],"total":0,"page":1,"pageSize":5,"maxPage":1,"error":"invalid request"}`.

#### Tests

##### filters by search

request = "{\"flights\":[{\"id\":1,\"flightNumber\":\"FM101\",\"origin\":\"KBP\",\"destination\":\"WAW\",\"departureTime\":\"2031-05-10T08:30\",\"arrivalTime\":\"2031-05-10T10:15\",\"status\":\"SCHEDULED\"},{\"id\":2,\"flightNumber\":\"FM204\",\"origin\":\"LWO\",\"destination\":\"PRG\",\"departureTime\":\"2031-05-10T09:45\",\"arrivalTime\":\"2031-05-10T11:05\",\"status\":\"DELAYED\"}],\"search\":\"waw\",\"status\":\"\",\"page\":1,\"pageSize\":5}"
expect filterFlightsJson(request) == "{\"flights\":[{\"id\":1,\"flightNumber\":\"FM101\",\"origin\":\"KBP\",\"destination\":\"WAW\",\"departureTime\":\"2031-05-10T08:30\",\"arrivalTime\":\"2031-05-10T10:15\",\"status\":\"SCHEDULED\"}],\"total\":1,\"page\":1,\"pageSize\":5,\"maxPage\":1,\"error\":\"\"}"

##### filters by status and paginates

request = "{\"flights\":[{\"id\":1,\"flightNumber\":\"FM101\",\"origin\":\"KBP\",\"destination\":\"WAW\",\"departureTime\":\"2031-05-10T08:30\",\"arrivalTime\":\"2031-05-10T10:15\",\"status\":\"SCHEDULED\"},{\"id\":2,\"flightNumber\":\"FM204\",\"origin\":\"LWO\",\"destination\":\"PRG\",\"departureTime\":\"2031-05-10T09:45\",\"arrivalTime\":\"2031-05-10T11:05\",\"status\":\"DELAYED\"},{\"id\":3,\"flightNumber\":\"FM317\",\"origin\":\"ODS\",\"destination\":\"IST\",\"departureTime\":\"2031-05-10T12:10\",\"arrivalTime\":\"2031-05-10T14:20\",\"status\":\"DELAYED\"}],\"search\":\"\",\"status\":\"DELAYED\",\"page\":2,\"pageSize\":1}"
expect filterFlightsJson(request) == "{\"flights\":[{\"id\":3,\"flightNumber\":\"FM317\",\"origin\":\"ODS\",\"destination\":\"IST\",\"departureTime\":\"2031-05-10T12:10\",\"arrivalTime\":\"2031-05-10T14:20\",\"status\":\"DELAYED\"}],\"total\":2,\"page\":2,\"pageSize\":1,\"maxPage\":2,\"error\":\"\"}"

##### invalid request

expect filterFlightsJson("not json") == "{\"flights\":[],\"total\":0,\"page\":1,\"pageSize\":5,\"maxPage\":1,\"error\":\"invalid request\"}"
