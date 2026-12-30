plugins {
    id("com.android.application") version "8.9.2" apply false
    id("org.jetbrains.kotlin.android") version "2.1.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.20" apply false
    id("org.jetbrains.dokka") version "2.1.0" apply false
}

// Keep Detekt separate from the application's Kotlin compiler classpath.
tasks.register<Exec>("detekt") {
    group = "verification"
    description = "Run checksum-pinned Detekt against application and test Kotlin sources."
    workingDir(rootDir)
    commandLine("bash", "scripts/run-detekt.sh")
}
