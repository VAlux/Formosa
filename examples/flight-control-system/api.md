@import std/foundation.md
@import config.md
@import domain.md
@import ui.md

# Flight Control App Wiring

Self-contained browser asset composition. The native runtime serves one HTML
document plus a narrow transition policy endpoint; there are no static asset
routes and no persisted store writes.

## Struct: HttpResponse

- status: int
- contentType: string
- body: string

### Flow: renderAppHtml(config: AppConfig, styles: string, script: string, indexBody: string, detailBody: string) -> body: string

part1 = concatString("<!doctype html>\n<html lang='en'>\n<head>\n<meta charset='utf-8'>\n<meta name='viewport' content='width=device-width, initial-scale=1'>\n<title>", config.text.appName)
part2 = concatString(part1, "</title>\n<style>\n")
part3 = concatString(part2, styles)
part4 = concatString(part3, "\n</style>\n</head>\n<body>\n")
part5 = concatString(part4, indexBody)
part6 = concatString(part5, "\n")
part7 = concatString(part6, detailBody)
part8 = concatString(part7, "\n<script type='module'>\n")
part9 = concatString(part8, script)
part10 = concatString(part9, "\n</script>\n</body>\n</html>\n")
body = part10

### Flow: seedFlightsJson(config: AppConfig) -> body: string

flight1 = {"id": 1, "flightNumber": "FM101", "origin": "KBP", "destination": "WAW", "departureTime": "2031-05-10T08:30", "arrivalTime": "2031-05-10T10:15", "status": config.statuses.scheduled}
flight2 = {"id": 2, "flightNumber": "FM204", "origin": "LWO", "destination": "PRG", "departureTime": "2031-05-10T09:45", "arrivalTime": "2031-05-10T11:05", "status": config.statuses.delayed}
flight3 = {"id": 3, "flightNumber": "FM317", "origin": "ODS", "destination": "IST", "departureTime": "2031-05-10T12:10", "arrivalTime": "2031-05-10T14:20", "status": config.statuses.departed}
flight4 = {"id": 4, "flightNumber": "FM428", "origin": "HRK", "destination": "VIE", "departureTime": "2031-05-10T13:40", "arrivalTime": "2031-05-10T15:10", "status": config.statuses.inAir}
flight5 = {"id": 5, "flightNumber": "FM539", "origin": "DNK", "destination": "BER", "departureTime": "2031-05-10T15:25", "arrivalTime": "2031-05-10T17:00", "status": config.statuses.landed}
flight6 = {"id": 6, "flightNumber": "FM650", "origin": "IFO", "destination": "RIX", "departureTime": "2031-05-10T18:00", "arrivalTime": "2031-05-10T19:55", "status": config.statuses.cancelled}
flights = [flight1, flight2, flight3, flight4, flight5, flight6]
seed = {"nextId": 7, "flights": flights}
body = flightSeedDataToJson(seed)

### Flow: isTransitionApi(method: string, path: string) -> result: bool

isPost = eqString(method, "POST")
isPath = eqString(path, "/api/can-transition")
result = isPost and isPath

### Flow: routeId(method: string, path: string) -> result: int

isGet = eqString(method, "GET")
isRoot = eqString(path, "/")
isTransition = isTransitionApi(method, path)
result = if isGet then if isRoot then 1 else 3 else if isTransition then 2 else 4

### Flow: transitionDecisionJson(config: AppConfig, requestBody: string) -> body: string

decoded = transitionRequestFromJson(requestBody)
allowed = if decoded.ok then canTransition(config.statuses, decoded.value.fromStatus, decoded.value.toStatus) else false
error = if decoded.ok then "" else decoded.error
decision = {"allowed": allowed, "error": error}
body = transitionDecisionToJson(decision)

### Flow: responseStatus(routeId: int) -> status: int

status = if eq(routeId, 3) then 404 else if eq(routeId, 4) then 405 else 200

### Flow: responseContentType(config: AppConfig, routeId: int) -> contentType: string

contentType = if eq(routeId, 2) then config.contentTypes.json else if eq(routeId, 1) then config.contentTypes.html else config.contentTypes.text

### Flow: responseBody(config: AppConfig, routeId: int, requestBody: string) -> body: string

seed = seedFlightsJson(config)
script = renderAppJs(seed)
styles = renderStylesCss()
indexBody = renderIndexBody(config)
detailBody = renderDetailBody(config)
appBody = renderAppHtml(config, styles, script, indexBody, detailBody)
transitionBody = transitionDecisionJson(config, requestBody)
body = if eq(routeId, 1) then appBody else if eq(routeId, 2) then transitionBody else if eq(routeId, 3) then "Not Found\n" else "Method Not Allowed\n"

### Flow: responseForRequest(config: AppConfig, method: string, path: string, requestBody: string) -> response: HttpResponse

selectedRoute = routeId(method, path)
status = responseStatus(selectedRoute)
contentType = responseContentType(config, selectedRoute)
body = responseBody(config, selectedRoute, requestBody)
response = {"status": status, "contentType": contentType, "body": body}
