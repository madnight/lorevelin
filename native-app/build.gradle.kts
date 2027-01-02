import org.jetbrains.dokka.gradle.engine.parameters.VisibilityModifier

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.dokka")
}
android {
    namespace = "org.beuke.localreader"
    compileSdk = 35
    defaultConfig {
        applicationId = "org.beuke.localreader"
        minSdk = 26
        targetSdk = 35
        versionCode = 18
        versionName = "0.0.15"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    buildTypes { debug { applicationIdSuffix = ".preview" } }
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/offline-assets"))
    sourceSets["androidTest"].assets.srcDir(layout.buildDirectory.dir("generated/document-test-assets"))
    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("generated/native-libs"))
    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("generated/stt-native-libs"))
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17"; allWarningsAsErrors = true }
    packaging {
        jniLibs.useLegacyPackaging = true
        // Prebuilt libraries are already stripped; preserve their verified release bytes.
        jniLibs.keepDebugSymbols += setOf("**/libonnxruntime.so", "**/libonnxruntime4j_jni.so", "**/libsherpa-onnx-jni.so")
    }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.media3:media3-session:1.6.1")
    implementation("androidx.media3:media3-exoplayer:1.6.1")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jsoup:jsoup:1.18.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // prepare-stt-assets.py stages these checksum-pinned artifacts; no duplicate native runtime.
    implementation(files(layout.buildDirectory.file("generated/stt-libs/onnxruntime-android-1.27.0.aar")))
    implementation(files(layout.buildDirectory.file("generated/stt-libs/sherpa-onnx-1.13.4.jar")))
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // PDFBox brings an old crypto provider; keep the mutually compatible current security release.
    implementation("org.bouncycastle:bcprov-jdk15to18:1.87")
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.87")
    implementation("org.bouncycastle:bcutil-jdk15to18:1.87")
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250107")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.05.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

dokka {
    dokkaPublications.html {
        moduleName.set("Lorevelin")
        outputDirectory.set(layout.buildDirectory.dir("docs/api"))
        offlineMode.set(true)
        suppressInheritedMembers.set(true)
        includes.from(rootProject.file("docs/dokka-module.md"))
    }
    dokkaSourceSets.configureEach {
        documentedVisibilities.set(setOf(VisibilityModifier.Public, VisibilityModifier.Internal,
            VisibilityModifier.Protected, VisibilityModifier.Private))
        sourceLink {
            localDirectory.set(file("src/main/kotlin"))
            remoteUrl("https://github.com/madnight/lorevelin/tree/main/native-app/src/main/kotlin")
            remoteLineSuffix.set("#L")
        }
    }
}
