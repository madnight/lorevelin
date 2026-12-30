# ADR 0003 - Enforce Kotlin static analysis in CI

**Status:** Accepted.

**Context:** Lorevelin uses Kotlin 2.1, Gradle 8.11 and native Android APIs. Lint and tests are useful but do not enforce code complexity and idiomatic Kotlin conventions.

**Decision:** Add [Detekt](https://github.com/detekt/detekt) 1.23.8 via its checksum-pinned standalone CLI, exposed as a Gradle verification task. Keep the stable release independent of the app compiler; analyze all Kotlin source sets, publish HTML/XML/SARIF in CI, and fail on new findings. Keep default rules with focused Compose conventions and a reviewed, explicit baseline of existing debt; never regenerate it in CI.

**Trade-offs:** Syntax analysis does not provide complete type-resolved diagnostics. Initial baseline entries are real reviewable maintenance debt or intentional boundary/style exceptions, not evidence that the underlying issues are fixed. Android lint, compilation, integration and unit tests continue to enforce other aspects of correctness.

**Revisit:** Reduce the baseline incrementally; adopt type-resolved Detekt after verifying compatibility with the chosen Kotlin and Android Gradle toolchain.
