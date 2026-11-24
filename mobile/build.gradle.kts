import com.android.build.gradle.internal.tasks.L8DexDesugarLibTask
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.gradle.api.DefaultTask
import org.gradle.api.provider.Property
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.android.application)
}

// Optional local-only input. CI and ordinary source builds contain no accessory identity.
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) {
        file.inputStream().use(::load)
    }
}
val localAuthenticationAssets = providers.environmentVariable("DIPLAY_AUTH_ASSETS_DIR")
    .orNull?.let { file(it).canonicalFile }
    ?: rootProject.file(".private/runtime-assets").takeIf { it.isDirectory }?.canonicalFile
    ?: rootProject.file("auth-assets").takeIf { it.isDirectory }?.canonicalFile

// Optional local-only OpenHC identity directory (never committed to git).
val localOpenHcIdentityDir = providers.environmentVariable("OPENHC_IDENTITY_DIR")
    .orNull?.let { file(it).canonicalFile }
    ?: providers.gradleProperty("openhc.identity.dir").orNull?.let { file(it).canonicalFile }
    ?: localProperties.getProperty("openhc.identity.dir")?.trim()?.takeIf { it.isNotEmpty() }
        ?.let { file(it).canonicalFile }

// Optional local-only ICCOA CarLink OEM SDK directory (icar-sdk.dex + arm64-v8a/*.so, never committed).
val localIccoaSdkDir = providers.environmentVariable("ICCOA_SDK_DIR")
    .orNull?.let { file(it).canonicalFile }
    ?: providers.gradleProperty("iccoa.sdk.dir").orNull?.let { file(it).canonicalFile }
    ?: localProperties.getProperty("iccoa.sdk.dir")?.trim()?.takeIf { it.isNotEmpty() }
        ?.let { file(it).canonicalFile }

android {
    namespace = "com.shilapi.xcertplay"
    testBuildType = providers.gradleProperty("legacyInstrumentationBuildType").getOrElse("debug")
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.shihab.diplay"
        minSdk = 17
        targetSdk = 37
        multiDexEnabled = true
        multiDexKeepProguard = file("multidex-config.pro")
        testInstrumentationRunner = "com.shilapi.xcertplay.T3LegacyInstrumentation"
        versionCode = 159
        versionName = "0.4.1"

    }


    localAuthenticationAssets?.let { sourceSets.getByName("main").assets.srcDir(it) }
    localOpenHcIdentityDir?.takeIf { it.isDirectory }?.let { sourceSets.getByName("main").assets.srcDir(it) }

    signingConfigs {
        create("release") {
            val localKeystore = rootProject.file("release-signing.jks").takeIf { it.isFile }
                ?: rootProject.file("release-signing.keystore").takeIf { it.isFile }
            storeFile = providers.environmentVariable("ANDROID_KEYSTORE_PATH")
                .orNull?.let { file(it) } ?: localKeystore ?: file("missing-release-keystore.jks")
            // No default signing credentials (docs/RELEASE_SIGNING.md): without
            // explicit ANDROID_KEY* variables the values stay empty and
            // verifyReleaseSigningIdentity refuses the build with the reason.
            storePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").orElse("").get()
            keyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").orElse("").get()
            keyPassword = providers.environmentVariable("ANDROID_KEY_PASSWORD").orElse("").get()
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".hudtest"
            versionNameSuffix = "-hud-test"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = false
            proguardFiles("release-dex.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
        isCoreLibraryDesugaringEnabled = true
    }
}

val authenticationProbeRuntime by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

// AGP 9.3 shrinks test L8 separately, shadowing target-app methods on native multidex Android.
// Keep a complete compatibility library in the test APK only; production remains unchanged.
afterEvaluate {
    tasks.withType<L8DexDesugarLibTask>().configureEach {
        if (name.endsWith("AndroidTest")) {
            keepRulesConfigurations.add("-keep class j$.** { *; }")
        }
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    implementation(project(":common"))
    implementation(project(":shared"))
    // The merged Android Auto receiver. DiPlayApplication extends its App class, so this has to
    // be on the app's own classpath rather than only inside :common.
    implementation(project(":autoreceiver"))
    implementation("androidx.multidex:multidex:2.0.1")
    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    authenticationProbeRuntime(libs.bouncycastle)
    authenticationProbeRuntime("org.jetbrains.kotlin:kotlin-stdlib:${libs.versions.kotlin.get()}")
}

abstract class VerifyDiPlaySigningTask : DefaultTask() {
    @get:org.gradle.api.tasks.Internal abstract val keyStoreFile: RegularFileProperty
    @get:Input abstract val keyStorePassword: Property<String>
    @get:Input abstract val keyAlias: Property<String>
    @get:Input abstract val keyPassword: Property<String>

    @TaskAction fun verify() {
        val keyFile = keyStoreFile.orNull?.asFile
        check(keyFile?.isFile == true && keyStorePassword.get().isNotBlank() &&
            keyAlias.get().isNotBlank() && keyPassword.get().isNotBlank()) {
            "Release requires the original DiPlay signing keystore and explicit ANDROID_KEY* variables. Debug signing is forbidden."
        }
        val secret = keyStorePassword.get().toCharArray()
        val store = KeyStore.getInstance(KeyStore.getDefaultType())
        try {
            keyFile!!.inputStream().use { store.load(it, secret) }
        } catch (error: Exception) {
            throw GradleException("Release signing keystore cannot be opened", error)
        } finally {
            secret.fill(0.toChar())
        }
        val alias = keyAlias.get()
        check(store.isKeyEntry(alias)) { "Release signing alias is not a private key entry" }
        val privateKey = runCatching { store.getKey(alias, keyPassword.get().toCharArray()) }.getOrNull()
        check(privateKey is java.security.PrivateKey) { "Release signing private key cannot be unlocked with ANDROID_KEY_PASSWORD" }
        val cert = store.getCertificate(alias) ?: throw GradleException("Release signing certificate not found")
        val fingerprint = MessageDigest.getInstance("SHA-256")
            .digest(cert.encoded).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        check(fingerprint.equals("bca015c0cb43469fee55539b4054ff862671e7b41e6612eee0cb8566d327b7ae", true)) {
            "Release certificate differs from v0.2.21; refusing to create an update-incompatible APK."
        }
    }
}
val verifyReleaseSigningIdentity by tasks.registering(VerifyDiPlaySigningTask::class) {
    group = "verification"
    description = "Validate the original DiPlay release certificate before any release APK is signed."
    keyStoreFile.set(layout.file(providers.provider { android.signingConfigs.getByName("release").storeFile!! }))
    keyStorePassword.set(providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").orElse(""))
    keyAlias.set(providers.environmentVariable("ANDROID_KEY_ALIAS").orElse(""))
    keyPassword.set(providers.environmentVariable("ANDROID_KEY_PASSWORD").orElse(""))
}
tasks.matching { it.name == "validateSigningRelease" }.configureEach {
    dependsOn(verifyReleaseSigningIdentity)
}
// No implicit import. Only explicitly selected local runtime assets are allowed.
val credentialAssets = files(android.sourceSets.flatMap { source ->
    source.assets.directories.map { directory ->
        fileTree(directory) {
            include("**/offline-mfi/**", "**/openhc-identity.json", "**/icar-sdk.dex",
                "**/*.pk8", "**/*.p7b", "**/*.key",
                "**/*.pem", "**/*.p12", "**/*.pfx", "**/*.jks", "**/*.keystore")
        }
    }
})
val rejectBundledCredentials by tasks.registering {
    group = "verification"
    description = "Reject unexpected credential files in APK assets."
    val filesToCheck = credentialAssets
    val allowedMfi = localAuthenticationAssets?.let { dir ->
        listOf("identity.pk8", "certificate.p7b").map { dir.resolve("offline-mfi/$it").canonicalFile }.toSet()
    } ?: emptySet()
    val allowedOpenHc = localOpenHcIdentityDir?.takeIf { it.isDirectory }?.let { dir ->
        dir.resolve("openhc-identity.json").takeIf { it.isFile }?.canonicalFile?.let { setOf(it) }
    } ?: emptySet()
    val allowed = allowedMfi + allowedOpenHc
    inputs.files(filesToCheck)
    doLast {
        check(allowedMfi.all { it.isFile }) { "Explicit local authentication assets are incomplete" }
        val unexpected = filesToCheck.files.filter { it.canonicalFile !in allowed }
        check(unexpected.isEmpty()) { "Unexpected credential files in APK assets: $unexpected" }
    }
}
tasks.named("preBuild") { dependsOn(rejectBundledCredentials) }

// Car-test packages must be standalone. Keep ordinary source/CI builds identity-free.
val requireStandaloneAuthentication by tasks.registering {
    group = "verification"
    description = "Require the explicit runtime authentication input for a standalone car-test APK."
    val directory = localAuthenticationAssets
    doLast {
        check(directory != null) {
            "Standalone car builds require DIPLAY_AUTH_ASSETS_DIR; assembleDebug alone is source-only."
        }
        check(listOf("identity.pk8", "certificate.p7b").all {
            directory.resolve("offline-mfi/$it").let { file -> file.isFile && file.length() > 0 }
        }) { "Standalone CarPlay authentication files are missing or empty" }
    }
}
val verifyStandaloneAuthentication by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Validate standalone key/certificate matching and challenge signatures before packaging."
    dependsOn(requireStandaloneAuthentication, ":shared:bundleLibRuntimeToJarDebug")
    classpath(authenticationProbeRuntime,
        project(":shared").layout.buildDirectory.file(
            "intermediates/runtime_library_classes_jar/debug/bundleLibRuntimeToJarDebug/classes.jar"))
    mainClass.set("com.shilapi.xcertplay.mfi.LocalMfiProbe")
    localAuthenticationAssets?.let { args(it.resolve("offline-mfi").absolutePath) }
}
tasks.named("preBuild") { mustRunAfter(verifyStandaloneAuthentication) }
tasks.register("assembleStandaloneDebug") {
    group = "build"
    description = "Build a standalone car-test APK with explicitly provisioned authentication."
    dependsOn(verifyStandaloneAuthentication, "assembleDebug")
}

tasks.register("assembleStandaloneRelease") {
    group = "build"
    description = "Build a signed standalone APK with explicitly provisioned authentication."
    dependsOn(verifyStandaloneAuthentication, verifyReleaseSigningIdentity, "assembleRelease")
}

// Optional post-build ICCOA CarLink DEX/SO injector (NO-OP when iccoa.sdk.dir / ICCOA_SDK_DIR is unset).
tasks.register("injectIccoaDexDebug") {
    group = "build"
    description = "Optionally inject local icar-sdk.dex and arm64-v8a/*.so into the debug APK when iccoa.sdk.dir is configured."
    dependsOn("assembleDebug")
    val sdkDir = localIccoaSdkDir
    val apkDir = layout.buildDirectory.dir("outputs/apk/debug")
    val outDir = layout.buildDirectory.dir("outputs/apk/debug-iccoa")
    doLast {
        if (sdkDir == null || !sdkDir.isDirectory) {
            logger.lifecycle("injectIccoaDexDebug: iccoa.sdk.dir / ICCOA_SDK_DIR not configured; skipping.")
            return@doLast
        }
        val dexFile = sdkDir.resolve("icar-sdk.dex")
        if (!dexFile.isFile) {
            throw GradleException("injectIccoaDexDebug: missing ${dexFile.absolutePath}")
        }
        val baseApk = apkDir.get().asFile.listFiles()?.firstOrNull { it.extension == "apk" }
            ?: throw GradleException("injectIccoaDexDebug: debug APK not found in ${apkDir.get().asFile}")
        val targetDir = outDir.get().asFile.apply { mkdirs() }
        val injectedApk = targetDir.resolve(baseApk.nameWithoutExtension + "-iccoa-unaligned.apk")

        // Determine highest existing classesN.dex index and copy all APK entries + icar-sdk.dex + arm64-v8a/*.so
        var maxDexIndex = 1
        ZipFile(baseApk).use { zipIn ->
            val entries = zipIn.entries()
            while (entries.hasMoreElements()) {
                val name = entries.nextElement().name
                Regex("^classes(\\d*)\\.dex$").matchEntire(name)?.let { m ->
                    val idx = m.groupValues[1].toIntOrNull() ?: 1
                    if (idx > maxDexIndex) maxDexIndex = idx
                }
            }
            val nextDexName = "classes${maxDexIndex + 1}.dex"
            ZipOutputStream(injectedApk.outputStream().buffered()).use { zipOut ->
                val copyEntries = zipIn.entries()
                while (copyEntries.hasMoreElements()) {
                    val entry = copyEntries.nextElement()
                    if (entry.name.startsWith("META-INF/") && (entry.name.endsWith(".SF") || entry.name.endsWith(".RSA") || entry.name.endsWith(".DSA") || entry.name == "META-INF/MANIFEST.MF")) {
                        continue
                    }
                    val outEntry = ZipEntry(entry.name)
                    if (entry.method == ZipEntry.STORED) {
                        outEntry.method = ZipEntry.STORED
                        outEntry.size = entry.size
                        outEntry.compressedSize = entry.compressedSize
                        outEntry.crc = entry.crc
                    }
                    zipOut.putNextEntry(outEntry)
                    zipIn.getInputStream(entry).use { it.copyTo(zipOut) }
                    zipOut.closeEntry()
                }
                zipOut.putNextEntry(ZipEntry(nextDexName))
                dexFile.inputStream().use { it.copyTo(zipOut) }
                zipOut.closeEntry()

                val soDir = sdkDir.resolve("arm64-v8a")
                if (soDir.isDirectory) {
                    soDir.listFiles()?.filter { it.isFile && it.extension == "so" }?.forEach { soFile ->
                        zipOut.putNextEntry(ZipEntry("lib/arm64-v8a/${soFile.name}"))
                        soFile.inputStream().use { it.copyTo(zipOut) }
                        zipOut.closeEntry()
                    }
                }
            }
            logger.lifecycle("injectIccoaDexDebug: injected ${dexFile.name} as $nextDexName -> ${injectedApk.absolutePath}")
        }
    }
}
