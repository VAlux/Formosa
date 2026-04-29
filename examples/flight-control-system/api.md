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

### Flow: renderAppJs(config: AppConfig) -> body: string

constants = renderAppJsConstants(config)
utilities = renderAppJsUtilities(config)
data = renderAppJsData(config, seedFlightsJson(config))
listPage = renderAppJsListPage(config)
detailPanel = renderAppJsDetailPanel(config)
bootstrap = renderAppJsBootstrap(config)
part1 = concatString(constants, "\n\n")
part2 = concatString(part1, utilities)
part3 = concatString(part2, "\n\n")
part4 = concatString(part3, data)
part5 = concatString(part4, "\n\n")
part6 = concatString(part5, listPage)
part7 = concatString(part6, "\n\n")
part8 = concatString(part7, detailPanel)
part9 = concatString(part8, "\n\n")
part10 = concatString(part9, bootstrap)
body = concatString(part10, "\n")

### Flow: renderAppHtml(config: AppConfig) -> body: string

Return a complete, self-contained HTML document for the flight control system.
Requirements:

- include semantic HTML with a `<main>` element
- inline the complete CSS from `renderStylesCss(config)` inside one style element
- inline the complete JavaScript from `renderAppJs(config)` inside one module script element
- do not include link elements, external script source elements, form elements, iframes, images, stylesheet loads, preload links, prefetch links, or module imports that cause browser network requests
- include the list workspace from `renderIndexBody(config)`
- include the detail workspace from `renderDetailBody(config)` in the same document so detail viewing is instant and managed by JavaScript state
- all create, edit, delete, status transition, search, pagination, and detail interactions must be handled by local JavaScript state and DOM updates only

### Flow: responseForRequest(config: AppConfig) -> response: HttpResponse

body = renderAppHtml(config)
response = {"status": config.httpStatuses.ok, "contentType": config.contentTypes.html, "body": body}
