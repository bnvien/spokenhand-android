plugins { id("com.android.application") }

android {
    sourceSets.getByName("debug") {
        kotlin.directories.add("../shared/discovery/java")
        assets.srcDir("../shared/discovery/assets")
    }
    namespace = "dev.airhand.lab"
    buildFeatures { buildConfig = true }
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.airhand.lab"
        minSdk = 33
        targetSdk = 37
        versionCode = 1
        versionName = "0.1"
        testInstrumentationRunner = "dev.airhand.lab.Checks"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
