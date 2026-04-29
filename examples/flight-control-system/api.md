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

### renderAppJs(config: AppConfig, constants: string, utilities: string, data: string, listPage: string, detailPanel: string, bootstrap: string) -> body: string

Return one complete JavaScript module for the flight control browser app.
Requirements:

- generated C must not use unescaped literal percent signs in printf-style format strings; write `%%` for every
  literal percent sign, or avoid printf-style formatting APIs
- concatenate the provided JavaScript fragments in this exact order: `constants`, `utilities`, `data`, `listPage`, `detailPanel`, `bootstrap`
- put a blank line between fragments
- return only JavaScript source, with no script tag, markdown fence, import, export, prose, or extra binary/control bytes
- do not call any Formosa block, helper, or runtime function from the generated C; use only the string inputs provided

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

### Flow: renderAppJsData(config: AppConfig, seedJson: string) -> body: string

part1 = concatString("const initialStore = ", seedJson)
part2 = concatString(part1, ";\nconst initialFlights = Array.isArray(initialStore[jsonFields.flights]) ? initialStore[jsonFields.flights].map(cloneFlight) : [];\nconst initialNextId = Number(initialStore[jsonFields.nextId]);\nconst appState = {\n  flights: initialFlights,\n  selectedFlightId: null,\n  nextId: Number.isFinite(initialNextId) ? initialNextId : nextLocalId(initialFlights)\n};")
body = part2

### Flow: responseForRequest(config: AppConfig) -> response: HttpResponse

constants = renderAppJsConstants(config)
utilities = renderAppJsUtilities(config)
seed = seedFlightsJson(config)
data = renderAppJsData(config, seed)
listPage = renderAppJsListPage(config)
detailPanel = renderAppJsDetailPanel(config)
bootstrap = renderAppJsBootstrap(config)
script = renderAppJs(config, constants, utilities, data, listPage, detailPanel, bootstrap)
styles = renderStylesCss(config)
indexBody = renderIndexBody(config)
detailBody = renderDetailBody(config)
body = renderAppHtml(config, styles, script, indexBody, detailBody)
response = {"status": config.httpStatuses.ok, "contentType": config.contentTypes.html, "body": body}
