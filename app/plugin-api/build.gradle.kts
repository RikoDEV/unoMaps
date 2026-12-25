// SPDX-License-Identifier: Apache-2.0
// What a plugin and unoMaps share. Apache-2.0, unlike the rest, so that a plugin need not take unoMaps' licence.
plugins {
    id("com.android.library")
}

android {
    namespace = "pl.unomaps.plugin"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 29 }
    buildFeatures { aidl = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
