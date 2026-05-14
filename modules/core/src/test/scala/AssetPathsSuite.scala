import lang.model.{AssetContentType, AssetPaths}

class AssetPathsSuite extends munit.FunSuite:

  test("relativePath uses sanitized name plus content-type extension"):
    assertEquals(AssetPaths.relativePath("indexHtml", AssetContentType.Html, ""), "indexHtml.html")
    assertEquals(AssetPaths.relativePath("appCss", AssetContentType.Css, ""), "appCss.css")
    assertEquals(AssetPaths.relativePath("appJs", AssetContentType.JavaScript, ""), "appJs.js")

  test("relativePath honors @path directory and normalizes trailing slash"):
    assertEquals(AssetPaths.relativePath("indexHtml", AssetContentType.Html, "web"), "web/indexHtml.html")
    assertEquals(AssetPaths.relativePath("indexHtml", AssetContentType.Html, "web/"), "web/indexHtml.html")
    assertEquals(AssetPaths.relativePath("indexHtml", AssetContentType.Html, "web/static"), "web/static/indexHtml.html")

  test("sanitizeFilename replaces unsafe characters with underscores"):
    assertEquals(AssetPaths.sanitizeFilename("index html"), "index_html")
    assertEquals(AssetPaths.sanitizeFilename("a/b\\c"), "a_b_c")
    assertEquals(AssetPaths.sanitizeFilename(""), "asset")
    assertEquals(AssetPaths.sanitizeFilename("ok-name_2.0"), "ok-name_2.0")

  test("AssetContentType.fromMime resolves the supported MIMEs and rejects others"):
    assertEquals(AssetContentType.fromMime("text/html"), Some(AssetContentType.Html))
    assertEquals(AssetContentType.fromMime("text/css"), Some(AssetContentType.Css))
    assertEquals(AssetContentType.fromMime("text/javascript"), Some(AssetContentType.JavaScript))
    assertEquals(AssetContentType.fromMime("image/png"), None)
