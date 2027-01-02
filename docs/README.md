# Contributor guide

Start with [Architecture and component map](ARCHITECTURE.md). Lorevelin has one Android application module; the boundaries below describe responsibilities, not separate Gradle modules.

| If you are changing… | Read first |
|---|---|
| Voice selection, splitting, seek or progress | [Domain model and terminology](DOMAIN_MODEL.md) |
| Import, library migration, playback or export | [Data flow, state and recovery](DATA_FLOW.md) |
| A coroutine, file handle, player callback or native buffer | [Concurrency and performance](CONCURRENCY.md) |
| A permission, URI, network request or diagnostic | [Security and privacy](SECURITY.md) |
| Architecture and quality recommendations | [Focused Android and Kotlin audit](QUALITY-AUDIT.md) |
| Build configuration, tests or CI | [Development and verification](DEVELOPMENT.md) |
| A representation or architectural boundary | [Decision records](adr/README.md) |

The [native preview guide](native-kotlin.md) covers installation and device limitations. The [project README](../README.md) describes supported operations for users.

For the full generated Kotlin API reference, run `./gradlew :native-app:dokkaGenerate` and open `native-app/build/docs/api/index.html`. The CI build also publishes the HTML artifact.

- [Visual design](visual-design.md) - original palette and native reader components.

- [Offline speech recognition](offline-stt.md)
