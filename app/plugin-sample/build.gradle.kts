// A plugin with made-up markers, to try the plugin system with and to copy from. Not for drivers.
plugins {
    id("com.android.application")
}

android {
    namespace = "pl.unomaps.sample"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "pl.unomaps.sample"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":plugin-api"))
}
