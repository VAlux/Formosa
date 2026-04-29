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

### Flow: responseForRequest(config: AppConfig) -> response: HttpResponse

seed = seedFlightsJson(config)
script = renderAppJs(seed)
styles = renderStylesCss()
indexBody = renderIndexBody(config)
detailBody = renderDetailBody(config)
body = renderAppHtml(config, styles, script, indexBody, detailBody)
response = {"status": config.httpStatuses.ok, "contentType": config.contentTypes.html, "body": body}
