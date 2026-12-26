import java.io.ByteArrayOutputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.android.compose.screenshot")
}

// The NDK that is installed, whichever it is: without naming it the native libraries go into the app unstripped, and the
// routing library is hundreds of megabytes that way.
private val installedNdk: String? = run {
    val local = rootDir.resolve("local.properties").takeIf { it.isFile }
        ?.let { file -> Properties().apply { file.inputStream().use(::load) }.getProperty("sdk.dir") }
    val sdk = local ?: System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
    sdk?.let { File(it, "ndk").listFiles().orEmpty().maxByOrNull { dir -> dir.name }?.name }
}

// The processors the Rust core is built for; libraries that carry more are cut to these.
private val processors = listOf("arm64-v8a", "x86_64")

// With -PperProcessor there is an APK for each processor beside the one for all: native code is most of the app.
private val perProcessor = providers.gradleProperty("perProcessor").isPresent

private val OPENFREEMAP = "https://tiles.openfreemap.org"

android {
    namespace = "pl.unomaps"
    installedNdk?.let { ndkVersion = it }
    // Previews under src/screenshotTest, rendered on this computer and compared with the pictures kept there.
    experimentalProperties["android.experimental.enableScreenshotTest"] = true
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "pl.unomaps"
        minSdk = 29
        // Gradle takes either this or a split by processor.
        if (!perProcessor) ndk { abiFilters += processors }
        targetSdk = 36
        // A release sets both (.github/release-build.sh).
        versionCode = providers.gradleProperty("versionCode").map(String::toInt).getOrElse(1)
        versionName = providers.gradleProperty("versionName").getOrElse("0.1.0")
        // Public demo services, for development only; our node proxies replace them.
        buildConfigField("String", "PHOTON_URL", "\"https://photon.komoot.io\"")
        buildConfigField("String", "OVERPASS_URL", "\"https://overpass-api.de/api/interpreter\"")
        // Our own routing server does not exist yet. 10.0.2.2 is the computer an emulator runs on;
        // for a real phone pass -PvalhallaUrl=http://<computer address>:8002.
        val valhalla = providers.gradleProperty("valhallaUrl").getOrElse("http://10.0.2.2:8002")
        buildConfigField("String", "VALHALLA_URL", "\"$valhalla\"")
        // Where the map is drawn from: OpenFreeMap, or your own copy of it (-PtilesUrl=https://tiles.example.org).
        val tiles = providers.gradleProperty("tilesUrl").getOrElse(OPENFREEMAP).trimEnd('/')
        buildConfigField("String", "TILES_URL", "\"$tiles\"")
        // unoMaps nodes and token issuers (server/), comma separated: each an Oblivious HTTP gateway, or a relay's
        // path to one, optionally followed by # and the key fingerprint the server prints.
        val node = providers.gradleProperty("nodeUrl").getOrElse("http://10.0.2.2:8787/ohttp")
        val issuer = providers.gradleProperty("issuerUrl").getOrElse("http://10.0.2.2:8788/ohttp")
        buildConfigField("String", "NODE_URL", "\"$node\"")
        buildConfigField("String", "ISSUER_URL", "\"$issuer\"")
        // The signed list of servers drivers may choose from, and the public key it is signed with (server/README.md).
        // Without both the app offers no list.
        val serversUrl = providers.gradleProperty("serversUrl").getOrElse("")
        val serversKey = providers.gradleProperty("serversKey").getOrElse("")
        buildConfigField("String", "SERVERS_URL", "\"$serversUrl\"")
        buildConfigField("String", "SERVERS_KEY", "\"$serversKey\"")
    }
    // The release key is the publisher's own: `keystore.properties` beside this project names it, and stays out of git.
    val keys = rootProject.file("keystore.properties").takeIf { it.isFile }?.let { file ->
        Properties().apply { file.inputStream().use(::load) }
    }
    if (keys != null) signingConfigs.create("release") {
        storeFile = rootProject.file(keys.getProperty("storeFile"))
        storePassword = keys.getProperty("storePassword")
        keyAlias = keys.getProperty("keyAlias")
        keyPassword = keys.getProperty("keyPassword")
    }
    buildTypes {
        getByName("release") {
            // Without a key the release still builds, unsigned.
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // The release as it will run, to try it against the development servers: optimized, signed with the debug key so
        // that it installs over a debug build, and allowed plain HTTP. A debug build is several times slower to start
        // and to scroll, and says nothing about how the app feels. Not a release.
        create("optimized") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
        // The debug app as an Android Automotive one, to try the car screens on that emulator. Not a release.
        create("automotive") {
            initWith(getByName("debug"))
            matchingFallbacks += "debug"
        }
    }
    if (perProcessor) {
        splits.abi {
            isEnable = true
            reset()
            include(*processors.toTypedArray())
            isUniversalApk = true
        }
        // The one for all would otherwise take every processor its libraries know.
        packaging.jniLibs.excludes += listOf("armeabi", "armeabi-v7a", "x86", "mips", "mips64", "riscv64").map { "lib/$it/**" }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// The shared Rust core: built for the phone's and the emulator's processors, with Kotlin bindings generated from it.
val rustRoot = rootDir.parentFile
val rustOut = layout.buildDirectory.dir("rust")
val ndkDirectory = androidComponents.sdkComponents.sdkDirectory.map { sdk ->
    sdk.asFile.resolve("ndk").listFiles().orEmpty().maxByOrNull { it.name }
        ?: error("Install the Android NDK: it builds the Rust core")
}
val windows = System.getProperty("os.name").startsWith("Windows")

abstract class CargoCore : DefaultTask() {
    @get:Internal abstract val root: DirectoryProperty
    @get:Internal abstract val ndk: DirectoryProperty
    @get:OutputDirectory abstract val jniLibs: DirectoryProperty
    @get:OutputDirectory abstract val kotlin: DirectoryProperty
    @get:javax.inject.Inject abstract val exec: ExecOperations

    @TaskAction
    fun build() {
        val windows = System.getProperty("os.name").startsWith("Windows")
        val host = when {
            windows -> "windows-x86_64"
            System.getProperty("os.name").startsWith("Mac") -> "darwin-x86_64"
            else -> "linux-x86_64"
        }
        val tools = ndk.get().asFile.resolve("toolchains/llvm/prebuilt/$host/bin")
        val root = root.get().asFile
        // Where cargo builds may be set per machine, so ask.
        val metadata = ByteArrayOutputStream()
        exec.exec {
            workingDir = root
            commandLine("cargo", "metadata", "--format-version", "1", "--no-deps")
            standardOutput = metadata
        }
        @Suppress("UNCHECKED_CAST")
        val target = File((groovy.json.JsonSlurper().parseText(metadata.toString()) as Map<String, Any>)["target_directory"] as String)

        for ((triple, abi) in listOf("aarch64-linux-android" to "arm64-v8a", "x86_64-linux-android" to "x86_64")) {
            val clang = tools.resolve("${triple}29-clang" + if (windows) ".cmd" else "").absolutePath
            exec.exec {
                workingDir = root
                environment("CARGO_TARGET_${triple.uppercase().replace('-', '_')}_LINKER", clang)
                environment("CC_${triple.replace('-', '_')}", clang)
                environment("AR_${triple.replace('-', '_')}", tools.resolve("llvm-ar" + if (windows) ".exe" else "").absolutePath)
                commandLine("cargo", "build", "--release", "-p", "unomaps-core", "--lib", "--target", triple)
            }
            target.resolve("$triple/release/libunomaps_core.so")
                .copyTo(jniLibs.get().asFile.resolve("$abi/libunomaps_core.so"), overwrite = true)
        }
        // The bindings are read out of a build of the library for this computer.
        exec.exec {
            workingDir = root
            commandLine("cargo", "build", "-p", "unomaps-core", "--lib")
        }
        val library = listOf("unomaps_core.dll", "libunomaps_core.so", "libunomaps_core.dylib")
            .map { target.resolve("debug/$it") }.first { it.exists() }
        exec.exec {
            workingDir = root
            commandLine(
                "cargo", "run", "-p", "unomaps-core", "--features", "bindgen", "--bin", "uniffi-bindgen", "--",
                "generate", "--library", library.absolutePath, "--language", "kotlin", "--no-format",
                "--out-dir", kotlin.get().asFile.absolutePath,
            )
        }
    }
}

val cargoCore = tasks.register<CargoCore>("cargoCore") {
    root.set(rustRoot)
    ndk.set(layout.dir(ndkDirectory))
    jniLibs.set(rustOut.map { it.dir("jniLibs") })
    kotlin.set(rustOut.map { it.dir("kotlin") })
    // Cargo knows better than Gradle whether anything changed.
    outputs.upToDateWhen { false }
}

androidComponents.onVariants { variant ->
    variant.sources.jniLibs?.addGeneratedSourceDirectory(cargoCore, CargoCore::jniLibs)
    variant.sources.java?.addGeneratedSourceDirectory(cargoCore, CargoCore::kotlin)
}

dependencies {
    implementation(project(":plugin-api"))
    implementation("net.java.dev.jna:jna:5.17.0@aar")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("org.maplibre.compose:maplibre-compose:0.21.0")
    runtimeOnly("org.maplibre.compose:maplibre-compose-runtime-opengl-android:0.21.0")
    implementation("com.stadiamaps.ferrostar:core:0.61.0")
    implementation("androidx.car.app:app:1.7.0")
    "debugImplementation"("androidx.car.app:app-projected:1.7.0")
    "releaseImplementation"("androidx.car.app:app-projected:1.7.0")
    "optimizedImplementation"("androidx.car.app:app-projected:1.7.0")
    "automotiveImplementation"("androidx.car.app:app-automotive:1.7.0")
    implementation("com.squareup.okhttp3:okhttp")
    implementation(platform("com.squareup.okhttp3:okhttp-bom:5.3.2"))
    // Routing on the phone, where there is no connection. Its tiles are the server's own.
    implementation("io.github.rallista:valhalla-mobile:0.6.6")
    implementation("io.github.rallista:valhalla-models-config:0.6.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    "screenshotTestImplementation"("com.android.tools.screenshot:screenshot-validation-api:0.0.1-alpha16")
    "screenshotTestImplementation"("androidx.compose.ui:ui-tooling")
}
