@import std/foundation.md
@import std/runtime/fs.md
@import config.md
@import domain.md
@import ui.md

# Flight Control API Wiring

Deterministic route selection, response metadata, and persistence wiring.

### Flow: renderAppJs(config: AppConfig) -> body: string

constants = renderAppJsConstants(config)
utilities = renderAppJsUtilities(config)
apiClient = renderAppJsApiClient(config)
listPage = renderAppJsListPage(config)
detailPage = renderAppJsDetailPage(config)
bootstrap = renderAppJsBootstrap(config)
part1 = concatString(constants, "\n\n")
part2 = concatString(part1, utilities)
part3 = concatString(part2, "\n\n")
part4 = concatString(part3, apiClient)
part5 = concatString(part4, "\n\n")
part6 = concatString(part5, listPage)
part7 = concatString(part6, "\n\n")
part8 = concatString(part7, detailPage)
part9 = concatString(part8, "\n\n")
part10 = concatString(part9, bootstrap)
body = concatString(part10, "\n")

### Flow: isStaticRoute(routes: RouteIds, routeId: int) -> result: bool

result = eq(routeId, routes.index) or eq(routeId, routes.detailPage) or eq(routeId, routes.styles) or eq(routeId, routes.appScript)

### Flow: responseContentType(config: AppConfig, routeId: int) -> contentType: string

isHtml = eq(routeId, config.routes.index) or eq(routeId, config.routes.detailPage)
isCss = eq(routeId, config.routes.styles)
isJs = eq(routeId, config.routes.appScript)
isJson = eq(routeId, config.routes.flightsList) or eq(routeId, config.routes.flightsCreate) or eq(routeId, config.routes.flightDetail) or eq(routeId, config.routes.flightUpdate) or eq(routeId, config.routes.flightDelete) or eq(routeId, config.routes.flightStatus)
contentType =
  if isHtml then
    do:
      yield config.contentTypes.html
  else
    do:
      selected =
        if isCss then
          do:
            yield config.contentTypes.css
        else
          do:
            cssFallback =
              if isJs then
                do:
                  yield config.contentTypes.javascript
              else
                do:
                  jsFallback = if isJson then config.contentTypes.json else config.contentTypes.text
                  yield jsFallback
            yield cssFallback
      yield selected

### Flow: staticBody(config: AppConfig, routeId: int) -> body: string

body =
  if eq(routeId, config.routes.index) then
    do:
      indexBody = renderIndexHtml(config)
      yield indexBody
  else
    do:
      detailOrOther =
        if eq(routeId, config.routes.detailPage) then
          do:
            detailBody = renderDetailHtml(config)
            yield detailBody
        else
          do:
            assetBody =
              if eq(routeId, config.routes.styles) then
                do:
                  cssBody = renderStylesCss(config)
                  yield cssBody
              else
                do:
                  scriptOrEmpty =
                    if eq(routeId, config.routes.appScript) then
                      do:
                        scriptBody = renderAppJs(config)
                        yield scriptBody
                    else
                      do:
                        yield ""
                  yield scriptOrEmpty
            yield assetBody
      yield detailOrOther

### Flow: writeStoreIfNeeded(storePath: string, shouldWrite: bool, storeJson: string) -> ok: bool
@effects fs.write

writeResult =
  if shouldWrite then
    do:
      saved = fsWriteText(storePath, storeJson)
      yield saved.ok
  else
    do:
      yield true
ok = writeResult

### Flow: ensureStoreFile(config: AppConfig, storePath: string) -> ok: bool
@effects fs.stat, fs.write

stat = fsStat(storePath)
ok =
  if stat.exists then
    do:
      yield true
  else
    do:
      seed = seedFlightsJson(config)
      saved = fsWriteText(storePath, seed)
      yield saved.ok

### Flow: notFoundBody(responses: ResponseTexts) -> body: string

body = responses.notFound

### Flow: methodNotAllowedBody(responses: ResponseTexts) -> body: string

body = responses.methodNotAllowed

### Flow: responseForRequest(config: AppConfig, method: string, path: string, requestBody: string, storePath: string) -> response: HttpResponse
@effects fs.read, fs.write

route = parseRoute(config, method, path)
contentType = responseContentType(config, route.routeId)
stored = fsReadText(storePath)
api = handleApi(config, route, requestBody, stored.content)
writeOk = writeStoreIfNeeded(storePath, api.shouldWrite, api.storeJson)
body =
  if isStaticRoute(config.routes, route.routeId) then
    do:
      staticResponseBody = staticBody(config, route.routeId)
      yield staticResponseBody
  else
    do:
      selectedBody =
        if eq(route.routeId, config.routes.notFound) then
          do:
            missingBody = notFoundBody(config.responses)
            yield missingBody
        else
          do:
            errorOrApiBody =
              if eq(route.routeId, config.routes.methodNotAllowed) then
                do:
                  methodBody = methodNotAllowedBody(config.responses)
                  yield methodBody
              else
                do:
                  yield api.body
            yield errorOrApiBody
      yield selectedBody
status =
  if isStaticRoute(config.routes, route.routeId) then
    do:
      yield config.httpStatuses.ok
  else
    do:
      selectedStatus =
        if eq(route.routeId, config.routes.notFound) then
          do:
            yield config.httpStatuses.notFound
        else
          do:
            methodOrApiStatus =
              if eq(route.routeId, config.routes.methodNotAllowed) then
                do:
                  yield config.httpStatuses.methodNotAllowed
              else
                do:
                  apiOrErrorStatus = if writeOk then api.status else config.httpStatuses.serverError
                  yield apiOrErrorStatus
            yield methodOrApiStatus
      yield selectedStatus
response = {"status": status, "contentType": contentType, "body": body}
