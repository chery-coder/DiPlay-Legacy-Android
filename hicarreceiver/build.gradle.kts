// :hicarreceiver — OpenHC (Huawei HiCar) receiver facade and platform adapter for DiPlay.
//
// Licensed under the GNU General Public License v3.0 (GPL-3.0).
// Architecture and protocol contracts reference GGBondLab/OpenHC
// (https://github.com/GGBondLab/OpenHC) and community compatibility work in
// LinkeZhang/OpenHC (https://github.com/LinkeZhang/OpenHC).
//
// Deliberate differences from upstream OpenHC app:
//   * Library module (no applicationId, no Compose UI) so DiPlay's native View HiCarActivity
//     keeps APK size small and stays compatible with minSdk = 17.
//   * Zero private credentials in the repository. Optional local-only build-time injection of
//     openhc-identity.json is supported via local.properties (`openhc.identity.dir`) or
//     environment variable (`OPENHC_IDENTITY_DIR`), alongside runtime user import.
//   * SDK-level gating (USB >= API 23, Wireless >= API 26) ensures safe degradation on legacy
//     Android 4.2-5.x head units without crashing.

import java.util.Properties

plugins {
    id("com.android.library")
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) {
        file.inputStream().use { load(it) }
    }
}

// Optional local-only openhc-identity.json directory. Never committed to version control.
val openhcIdentityDir = providers.environmentVariable("OPENHC_IDENTITY_DIR")
    .orNull?.takeIf { it.isNotBlank() }?.let { file(it).canonicalFile }
    ?: localProps.getProperty("openhc.identity.dir")
        ?.takeIf { it.isNotBlank() }?.let { file(it).canonicalFile }
    ?: rootProject.file(".private/openhc-identity").takeIf { it.isDirectory }?.canonicalFile

android {
    namespace = "com.shilapi.xcertplay.hicarreceiver"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        minSdk = 17
        multiDexEnabled = true
    }

    // Local openhc-identity.json injection is handled by :mobile's localOpenHcIdentityDir
    // (avoiding AGP 9.3 AndroidLibrarySourceSet cast errors while keeping rejectBundledCredentials active).

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
        isCoreLibraryDesugaringEnabled = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    implementation(libs.androidx.core.ktx)
    // Pure-Java QR matrix encoder (minSdk 17 safe, already used by :autoreceiver).
    implementation("com.google.zxing:core:3.5.3")
    // OpenHC core:auth (X25519 / Ed25519 lightweight API) and core:common JSON codec.
    implementation(libs.bouncycastle)
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")

    testImplementation(libs.junit)
    // Pure JVM org.json implementation so unit tests run fast without Robolectric overhead.
    testImplementation("org.json:json:20240303")
}
