@import std/foundation.md
@import config.md
@import domain.md
@import ui.md

# Flight Control App Wiring

Self-contained browser asset composition. The native runtime serves one HTML
document; there are no HTTP API routes, no static asset routes, and no persisted
store writes.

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

### Flow: responseForRequest(config: AppConfig) -> response: HttpResponse

seed = seedFlightsJson(config)
script = renderAppJs(seed)
styles = renderStylesCss()
indexBody = renderIndexBody(config)
detailBody = renderDetailBody(config)
body = renderAppHtml(config, styles, script, indexBody, detailBody)
response = {"status": config.httpStatuses.ok, "contentType": config.contentTypes.html, "body": body}
