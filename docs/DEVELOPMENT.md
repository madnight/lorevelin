# Development and verification

Use the pinned wrapper from the repository root. The [installation guide](../README.md#native-kotlin-preview) lists JDK, SDK, NDK and native build prerequisites. Prepare assets and native libraries before assembling a runnable APK:

```sh
python3 scripts/prepare-kotlin-assets.py
bash scripts/build-kotlin-espeak.sh
./gradlew --no-daemon :native-app:testDebugUnitTest :native-app:lintDebug :native-app:assembleDebug :native-app:assembleDebugAndroidTest
```

| Change | Evidence to collect |
|---|---|
| Segmentation, progress or PCM math | [JVM tests](../native-app/src/test/kotlin/org/beuke/localreader/). Include exact boundaries, invalid inputs and known output, not just internal call counts. |
| Storage or migration | [Installed-app tests](../native-app/src/androidTest/kotlin/org/beuke/localreader/) with isolated files. Reopen a new store, retry a partial attempt and verify the retained original. |
| Player, OCR, export or UI | Run Android integration. A passing pure-function test does not exercise a content provider, a native model or a service lifecycle. |
| Background or performance changes | Compare equivalent builds/devices, workloads and thermal conditions. Check cold start separately from warm playback. For Bluetooth, battery restrictions and interruptions use a physical device. |

The [CI workflow](../.github/workflows/android-kotlin.yml) is the executable build recipe: it runs Detekt, Kotlin compilation with warnings treated as errors, Android Lint, JVM tests, APK checks, release compilation, Dokka and offline Android 15 instrumentation. It also exercises cold media-key resume in three separate test phases. The idle soak is opt-in via `[idle-soak]` in a push commit message or PR title, or manual dispatch with a 10-minute default and optional 60-minute duration. A green ordinary build is not evidence that the soak ran. CI uploads test results and integration diagnostics; inspect the first failing stage before attributing a failure to application code. There is no enforced line-coverage threshold. Dokka generates the full API HTML including private declarations, and CI publishes it as a commit artifact.

Compose UI tests must distinguish UI-clock idleness from external IO, native inference and activity transitions. Use `waitUntil` for observable external completion instead of sleeps, and compare actual visible bounds for pinned controls. The pinned v1 Compose test dispatcher resumes work eagerly; the reader's lifecycle-aware collection explicitly uses Android's main dispatcher so an IO StateFlow producer cannot run UI collection inline. The alternative queued test context stalled this pinned test runner, so the existing rule remains unchanged. See [test synchronization](https://developer.android.com/develop/ui/compose/testing/synchronization) and the [v2 dispatcher rationale](https://developer.android.com/develop/ui/compose/testing/migrate-v2).

Keep behavior-preserving refactors separate from policy changes. Add a characterization case before moving a rule used by saved progress or export checkpoints. Update [domain contracts](DOMAIN_MODEL.md) if the meaning changes and record a durable trade-off in [ADRs](adr/README.md). Return to the [guide index](README.md).

## Kotlin static analysis

Run `./gradlew detekt` (or `bash scripts/run-detekt.sh`) before submitting changes. CI runs the same check and uploads HTML, Checkstyle XML and SARIF reports, including on failure. Detekt 1.23.8 is checksum-pinned and uses its default rules with adjustments for Compose naming and parameter lists, numeric property declarations and selected wildcard imports. It analyzes application, unit-test and instrumentation-test Kotlin sources. This standalone syntax analysis intentionally does not change the app compiler or add a runtime dependency; Android lint and compilation remain separate checks.

The reviewed baseline is down from 170 to 15 unique signatures (26 reported occurrences). The remaining findings cover large UI and service components, long integration tests and broad exception handlers at application boundaries. A signature can match multiple occurrences, so inspect the full report with `bash scripts/run-detekt.sh --all` when changing these areas. Findings outside the baseline fail CI. Remove entries as they are fixed; never regenerate the baseline automatically. Use `--create-baseline` only for a deliberately reviewed revision.

See [ADR 0003](adr/0003-detekt.md).
