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

The [CI workflow](../.github/workflows/android-kotlin.yml) is the executable build recipe: it runs Kotlin compilation with warnings treated as errors, Android Lint, JVM tests, APK checks and offline Android 15 instrumentation. The long idle soak has separate triggering conditions. A green ordinary build is not evidence that the soak ran. CI uploads test results and integration diagnostics; inspect the first failing stage before attributing a failure to application code. There is no enforced line-coverage target or generated API site in this build.

Keep behavior-preserving refactors separate from policy changes. Add a characterization case before moving a rule used by saved progress or export checkpoints. Update [domain contracts](DOMAIN_MODEL.md) if the meaning changes and record a durable trade-off in [ADRs](adr/README.md). Return to the [guide index](README.md).
