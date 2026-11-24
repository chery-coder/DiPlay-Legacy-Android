// :carlinkreceiver — ICCOA CarLink wireless projection receiver library (AGPL-3.0).
//
// Engineering architecture and real-vehicle fixes draw upon:
//   * PiggyBackBayonet/MiAuto (https://github.com/PiggyBackBayonet/MiAuto, AGPL-3.0)
//   * guo-zhc/MiAuto (https://gitee.com/guo-zhc/MiAuto, AGPL-3.0)
// See docs/CARLINK_MERGE_C0.md for attribution, external SDK injection, and compliance rules.
//
// Deliberate compliance boundaries:
//   * Zero closed-source binaries (.dex / .so) are committed to this repository.
//   * Optional compileOnly stubs are picked up only if a developer places stubs/icar-sdk-stubs.jar locally.
//   * androidx.room:room-runtime:2.4.3 is explicitly included because the ICCOA SDK Peer table
//     references androidx.room.* classes at runtime without bundling Room itself.
plugins {
    id("com.android.library")
}

android {
    namespace = "com.shilapi.xcertplay.carlink.receiver"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        minSdk = 17
        multiDexEnabled = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
        isCoreLibraryDesugaringEnabled = true
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    api(project(":carlinkcontract"))

    implementation("androidx.core:core-ktx:1.12.0")
    // Required by ICCOA CarLink SDK internal Peer persistence table (avoids NoClassDefFoundError).
    implementation("androidx.room:room-runtime:2.4.3")

    val localStubsJar = file("stubs/icar-sdk-stubs.jar")
    if (localStubsJar.isFile) {
        compileOnly(files(localStubsJar))
    }

    testImplementation(libs.junit)
}
