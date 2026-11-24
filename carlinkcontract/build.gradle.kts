// :carlinkcontract — pure Kotlin/JVM contract interfaces for ICCOA CarLink projection.
//
// Keeps all CarLink state, configuration, touch, availability, and engine abstractions free of
// Android framework or vendor SDK dependencies so :common can program against a clean contract
// and future clean-room implementations can swap behind :carlinkreceiver without UI changes.
plugins {
    id("com.android.library")
}

android {
    namespace = "com.shilapi.xcertplay.carlink.contract"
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
    testImplementation(libs.junit)
}
