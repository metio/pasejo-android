// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

import com.android.build.api.variant.AndroidComponentsExtension
import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The pasejo workspace that holds pasejo-mobile; a sibling checkout by default.
val pasejoDir: File =
    rootProject.file(providers.gradleProperty("pasejo.dir").getOrElse("../pasejo")).canonicalFile
val cargoTarget: File = layout.buildDirectory.dir("cargo").get().asFile

// pasejo-git sits outside the pasejo workspace with its own Cargo.lock, so it
// builds through its own manifest into a target directory of its own.
val gitManifest: File = File(pasejoDir, "crates/pasejo-git/Cargo.toml")
val gitTarget: File = layout.buildDirectory.dir("cargo-git").get().asFile
val minSdkLevel = 33
val abis = mapOf("arm64-v8a" to "aarch64-linux-android", "x86_64" to "x86_64-linux-android")

android {
    namespace = "wtf.metio.pasejo"
    compileSdk = 36
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "wtf.metio.pasejo"
        minSdk = minSdkLevel
        targetSdk = 36
        versionCode = 31637153
        versionName = "2027.1.2040553"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += abis.keys }
    }

    buildTypes {
        // The debug build installs beside the release one, under its own
        // name, sign-in scheme and keys, so development never touches the
        // device that is in daily use.
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    // Both flavors are the same app under the same application id, and a
    // release signs both with its one key. The store flavor adds the sign-up
    // in src/store, whose server field starts at the hosted service; the
    // F-Droid flavor leaves it out, and its set-up screen still connects to
    // any server, the hosted one included.
    flavorDimensions += "distribution"
    productFlavors {
        create("store") {
            dimension = "distribution"
        }
        create("fdroid") {
            dimension = "distribution"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    packaging {
        jniLibs.useLegacyPackaging = false
    }
}

/** Runs `command` in `directory`, building into `target`, and fails the build when it fails. */
fun run(
    command: List<String>,
    environment: Map<String, String> = emptyMap(),
    target: File = cargoTarget,
    directory: File = pasejoDir,
) {
    val process = ProcessBuilder(command)
        .directory(directory)
        .inheritIO()
        .apply {
            environment().putAll(environment)
            // askama resolves its templates through canonical paths, so cargo's
            // home must be spelled canonically where it sits behind a symlink.
            System.getenv("CARGO_HOME")?.let { environment()["CARGO_HOME"] = File(it).canonicalPath }
            environment()["CARGO_TARGET_DIR"] = target.path
        }
        .start()
    check(process.waitFor() == 0) { "${command.joinToString(" ")} failed" }
}

abstract class CargoTask : DefaultTask() {
    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty
}

val ndkDir = extensions.getByType(AndroidComponentsExtension::class.java).sdkComponents.ndkDirectory

// The build runs on Linux and macOS hosts. The NDK ships one LLVM toolchain
// per host; its macOS binaries are universal (x86_64 and arm64) but still sit
// under darwin-x86_64. The host build of the core, which the bindings are
// generated from and the JVM tests load, is a .dylib on macOS.
val hostOs: String = System.getProperty("os.name").lowercase()
val macHost = hostOs.startsWith("mac")
check(macHost || hostOs.startsWith("linux")) { "no NDK toolchain for the build host $hostOs" }
val ndkHostTag = if (macHost) "darwin-x86_64" else "linux-x86_64"
val hostLibrary = if (macHost) "dylib" else "so"

val cargoAndroid by tasks.registering(CargoTask::class) {
    description = "Cross-compiles pasejo-mobile and pasejo-git for every ABI the app ships."
    outputDir.set(layout.buildDirectory.dir("generated/jniLibs"))
    inputs.dir(File(pasejoDir, "crates"))
    inputs.file(File(pasejoDir, "Cargo.lock"))
    inputs.file(File(gitManifest.parentFile, "Cargo.lock"))
    doLast {
        val bin = ndkDir.get().asFile.resolve("toolchains/llvm/prebuilt/$ndkHostTag/bin")
        for ((abi, triple) in abis) {
            val clang = bin.resolve("$triple$minSdkLevel-clang").path
            val key = triple.uppercase().replace('-', '_')
            val lower = triple.replace('-', '_')
            val environment = mapOf(
                "CARGO_TARGET_${key}_LINKER" to clang,
                "CARGO_TARGET_${key}_RUSTFLAGS" to "-C link-arg=-Wl,-z,max-page-size=16384",
                "CC_$lower" to clang,
                "AR_$lower" to bin.resolve("llvm-ar").path,
                "CARGO_PROFILE_RELEASE_STRIP" to "symbols",
            )
            run(listOf("cargo", "build", "--locked", "--release", "--package", "pasejo-mobile", "--lib", "--target", triple), environment)
            run(
                listOf("cargo", "build", "--locked", "--release", "--manifest-path", gitManifest.path, "--lib", "--target", triple),
                environment,
                gitTarget,
            )
            val libraries = outputDir.get().asFile.resolve(abi)
            cargoTarget.resolve("$triple/release/libpasejo_mobile.so").copyTo(libraries.resolve("libpasejo_mobile.so"), overwrite = true)
            gitTarget.resolve("$triple/release/libpasejo_git.so").copyTo(libraries.resolve("libpasejo_git.so"), overwrite = true)
        }
    }
}

val cargoHost by tasks.registering {
    description = "Builds pasejo-mobile, pasejo-git and their binding generators for this computer."
    inputs.dir(File(pasejoDir, "crates"))
    inputs.file(File(pasejoDir, "Cargo.lock"))
    inputs.file(File(gitManifest.parentFile, "Cargo.lock"))
    outputs.file(cargoTarget.resolve("debug/libpasejo_mobile.$hostLibrary"))
    outputs.file(cargoTarget.resolve("debug/uniffi-bindgen"))
    outputs.file(gitTarget.resolve("debug/libpasejo_git.$hostLibrary"))
    outputs.file(gitTarget.resolve("debug/uniffi-bindgen"))
    doLast {
        run(listOf("cargo", "build", "--locked", "--package", "pasejo-mobile", "--features", "bindgen"))
        run(listOf("cargo", "build", "--locked", "--manifest-path", gitManifest.path, "--features", "bindgen"), target = gitTarget)
    }
}

val bindings by tasks.registering(CargoTask::class) {
    description = "Generates the Kotlin bindings of pasejo-mobile and pasejo-git."
    dependsOn(cargoHost)
    // The libraries carry the exported interface, so new bindings follow every change of it.
    inputs.file(cargoTarget.resolve("debug/libpasejo_mobile.$hostLibrary"))
    inputs.file(gitTarget.resolve("debug/libpasejo_git.$hostLibrary"))
    outputDir.set(layout.buildDirectory.dir("generated/uniffi"))
    doLast {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        // Each generator finds its crate's uniffi.toml through cargo metadata,
        // so it runs where cargo sees that crate.
        val libraries = mapOf(
            cargoTarget.resolve("debug/libpasejo_mobile.$hostLibrary") to pasejoDir,
            gitTarget.resolve("debug/libpasejo_git.$hostLibrary") to gitManifest.parentFile,
        )
        for ((library, directory) in libraries) {
            val generator = library.parentFile.resolve("uniffi-bindgen")
            run(
                listOf(generator.path, "generate", library.path, "--language", "kotlin", "--no-format", "--out-dir", out.path),
                directory = directory,
            )
        }
    }
}

androidComponents {
    onVariants { variant ->
        variant.sources.java?.addGeneratedSourceDirectory(bindings, CargoTask::outputDir)
        variant.sources.jniLibs?.addGeneratedSourceDirectory(cargoAndroid, CargoTask::outputDir)
    }
}

val cargoServer by tasks.registering {
    description = "Builds the pasejo server and the command line that the JVM tests run against."
    inputs.dir(File(pasejoDir, "crates"))
    inputs.dir(File(pasejoDir, "src"))
    inputs.file(File(pasejoDir, "Cargo.lock"))
    outputs.file(cargoTarget.resolve("debug/pasejo-server"))
    outputs.file(cargoTarget.resolve("debug/pasejo"))
    doLast {
        run(listOf("cargo", "build", "--locked", "--package", "pasejo-server", "--bin", "pasejo-server"))
        run(listOf("cargo", "build", "--locked", "--package", "pasejo", "--bin", "pasejo"))
    }
}

tasks.withType<Test>().configureEach {
    dependsOn(cargoHost, cargoServer)
    systemProperty("jna.library.path", listOf(cargoTarget, gitTarget).joinToString(File.pathSeparator) { it.resolve("debug").path })
    systemProperty("pasejo.server", cargoTarget.resolve("debug/pasejo-server").path)
    systemProperty("pasejo.cli", cargoTarget.resolve("debug/pasejo").path)
    // RouteModelReplayTest reads these traces, so other traces rerun the tests.
    val traces = System.getenv("PASEJO_MODEL_TRACES")?.let(::file) ?: rootProject.file("model/traces")
    inputs.dir(traces).withPropertyName("modelTraces").withPathSensitivity(PathSensitivity.RELATIVE)
}

dependencies {
    implementation("net.java.dev.jna:jna:5.19.1@aar")
    // Compose 1.12 (BOM 2026.08.00 and later) needs compileSdk 37.
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.browser:browser:1.10.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.credentials:credentials:1.6.0")
    // Credential Manager reaches androidx.fragment 1.2.5 through biometric
    // and appcompat, which ActivityResult registration does not support.
    implementation("androidx.fragment:fragment:1.8.9")
    implementation("androidx.compose.material:material-icons-core")
    // Background sync of the stores in git repositories.
    implementation("androidx.work:work-runtime:2.10.1")
    // QR codes of public keys and of new devices; pure Java, Apache-2.0.
    implementation("com.google.zxing:core:3.5.3")
    // The camera that scans a new device's QR code; AndroidX alone, without Play Services.
    implementation("androidx.camera:camera-camera2:1.7.0")
    implementation("androidx.camera:camera-lifecycle:1.7.0")
    implementation("androidx.camera:camera-view:1.7.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("net.java.dev.jna:jna:5.19.1")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.06.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    // ui-test-junit4 brings Espresso 3.5, which calls InputManager.getInstance, gone in Android 16.
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
