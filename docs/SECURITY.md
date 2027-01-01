# Trust boundaries and privacy

The network boundary is explicit article URLs and live title searches initiated in the Wikipedia
dialog. Autocomplete sends the trimmed query only to the selected public Wikipedia language
edition after a three-character threshold and debounce. It uses HTTPS, rejects nonpublic DNS
addresses, follows no API redirects, retains no cookies or history, and bounds the response.
Only a selected result enters the existing article import pipeline. `ArticleImporter` checks HTTPS, port and userinfo, restricts DNS results, handles redirects explicitly and limits response bytes. HTML is parsed as text rather than rendered as executable page content. Keep these checks on subsequent destinations, not just the initial URL. Speech and OCR use bundled assets, not remote inference.

`BookImporter` treats a picker URI as a stream provided by another process, not as a trusted filesystem path. It copies to private temporary storage with a size limit. EPUB entry paths, sizes and reading order are checked; PDF/OCR handles are scoped to the import. Library bodies, progress, voice choice and the resume clip are private app files. The manifest disables backup; app-private does not mean independently encrypted by the app. A user-requested WAV export crosses this boundary at Save.

The media service permits the app and trusted controllers to connect; app-specific open/seek/mark commands are restricted to the app package. Do not log book content, URLs, destination URIs or credentials when diagnosing a failed import. Existing test diagnostics are not a product analytics interface.

Sources: [manifest](../native-app/src/main/AndroidManifest.xml), [web importer](../native-app/src/main/kotlin/org/beuke/localreader/ArticleImporter.kt), [service](../native-app/src/main/kotlin/org/beuke/localreader/ReadingService.kt). See [recovery](DATA_FLOW.md) and [index](README.md).
