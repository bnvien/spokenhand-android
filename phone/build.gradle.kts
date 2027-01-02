plugins { id("com.android.application") }

android {
    sourceSets.getByName("debug") {
        assets.srcDir("../lab/src/debug/assets")
    }
    namespace = "dev.airhand.phone"
    buildFeatures { buildConfig = true; resValues = true }
    // The small ear for a spoken "Stop" (StopModel.kt) lies uncompressed in the app.
    androidResources { noCompress += "onnx" }
    compileSdk = 37
    sourceSets.getByName("main") {
        kotlin.directories.add("../shared/java")
        res.directories.add("../shared/res")
    }
    defaultConfig {
        applicationId = "dev.airhand.phone"
        minSdk = 35
        targetSdk = 37
        versionCode = 266
        versionName = "4.32.0"
        // The WebRTC library is the app's only native code. Phones of today and the lab emulators are arm64.
        ndk { abiFilters += "arm64-v8a" }
        testInstrumentationRunner = "dev.airhand.phone.PhoneProbe"
        // The one switch for pictures of the screen. On since 0.7.0: each
        // planner step sends OpenAI a small picture of the app in use, at a detail it can read, with the screen
        // text. Readable copies require a diagnostic window. No password or protected windows. Off: text only,
        // no screenshot is taken, kept or reused, and the accessibility service may not take one.
        val screenPictures = true
        buildConfigField("boolean", "SCREEN_PICTURES", "$screenPictures")
        // Every file there is a language of the assistant.
        buildConfigField("String", "LANGUAGES", "\"" + file("src/main/resources/languages").list()!!.filter { it.endsWith(".json") }.map { it.removeSuffix(".json") }.sorted().joinToString(" ") + "\"")
        resValue("bool", "screen_pictures", "$screenPictures")
    }
    buildTypes {
        debug {
            val commit = providers.exec {
                commandLine("git", "rev-parse", "HEAD")
                isIgnoreExitValue = true
            }.standardOutput.asText.get().trim()
            buildConfigField("String", "COMMIT", "\"$commit\"")
            applicationIdSuffix = ".testbed"
            // Only for test phones on an Intel machine: -PintelLab adds its libraries to the test app. Every other build stays arm64 alone.
            if (providers.gradleProperty("intelLab").isPresent) ndk { abiFilters += "x86_64" }
            versionNameSuffix = "-testbed"
        }
        create("personal") {
            initWith(getByName("release"))
            // Personal sideload only. No emulator hooks, instrumentation or debuggable flag.
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // WebRTC for the voice call with a camera, BSD-3-Clause. Maven Central AAR SHA-256
    // a7fce0bd117e52e7dcf5f89a8a706ff4b7c03fb54f496fb404a03f87b215e343
    implementation("io.github.webrtc-sdk:android:150.7871.10")
    // ONNX Runtime for the small ear for a spoken "Stop" (StopModel.kt), MIT. Maven Central AAR SHA-256
    // 077dec5e2d821234c7dc0aba584bec8f999854b546c754cab93a90741c56fbeb
    // Not an older, smaller one: before 1.24 it rounds more roughly on processors with matrix instructions.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.27.0")
    testImplementation("junit:junit:4.13.2")
}
