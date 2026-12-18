import com.android.build.gradle.internal.tasks.L8DexDesugarLibTask
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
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

// Optional local-only OpenHC identity directory (never committed to git).
val localOpenHcIdentityDir = providers.environmentVariable("OPENHC_IDENTITY_DIR")
    .orNull?.let { file(it).canonicalFile }
    ?: providers.gradleProperty("openhc.identity.dir").orNull?.let { file(it).canonicalFile }
    ?: localProperties.getProperty("openhc.identity.dir")?.trim()?.takeIf { it.isNotEmpty() }
        ?.let { file(it).canonicalFile }
    ?: rootProject.file(".private/openhc-identity").takeIf { it.isDirectory }?.canonicalFile

// Optional local-only ICCOA CarLink OEM SDK directory (icar-sdk.dex + arm64-v8a/*.so, never committed).
val localIccoaSdkDir = providers.environmentVariable("ICCOA_SDK_DIR")
    .orNull?.let { file(it).canonicalFile }
    ?: providers.gradleProperty("iccoa.sdk.dir").orNull?.let { file(it).canonicalFile }
    ?: localProperties.getProperty("iccoa.sdk.dir")?.trim()?.takeIf { it.isNotEmpty() }
        ?.let { file(it).canonicalFile }
    ?: rootProject.file("auth-assets/iccoa").takeIf { it.isDirectory }?.canonicalFile
    ?: rootProject.file(".private/iccoa").takeIf { it.isDirectory }?.canonicalFile

// Normal debug runs must stay clean even on the maintainer's signing machine.
// Keep the car-test task compatible, and support IDE/instrumentation via an explicit opt-in.
val standaloneDebug = providers.gradleProperty("diplay.standaloneDebug").orNull == "true" ||
    gradle.startParameter.taskNames.any { it.substringAfterLast(':') == "assembleStandaloneDebug" }

abstract class PrepareRuntimeAssets : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val mfi: ConfigurableFileCollection
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val openHc: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:javax.inject.Inject abstract val fileOps: FileSystemOperations

    @TaskAction fun prepare() {
        fileOps.sync {
            from(mfi) { into("offline-mfi") }
            from(openHc)
            into(outputDir)
        }
    }
}

// The SDK is injected after packaging. Derive its component ABI from that very dex, since
// optional developer stubs can omit superclasses and cannot prove Android can instantiate it.
abstract class IccoaComponentApi : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val dex: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val manifest: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val dexDump: RegularFileProperty
    @get:OutputFile abstract val outputJar: RegularFileProperty
    @get:javax.inject.Inject abstract val execOps: ExecOperations

    @TaskAction fun extract() {
        val apiXml = temporaryDir.resolve("api.xml")
        apiXml.outputStream().buffered().use { output ->
            execOps.exec {
                commandLine(dexDump.get().asFile, "-l", "xml", dex.get().asFile)
                standardOutput = output
            }
        }
        val parser = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }.newDocumentBuilder()
        fun Element.elements(tag: String): Sequence<Element> {
            val nodes = getElementsByTagName(tag)
            return (0 until nodes.length).asSequence().map { nodes.item(it) as Element }
        }
        val types = parser.parse(apiXml).documentElement.elements("class").associateBy {
            (it.parentNode as Element).getAttribute("name") + "." + it.getAttribute("name")
        }
        val declarations = parser.parse(manifest.get().asFile).documentElement
        ZipOutputStream(outputJar.get().asFile.outputStream().buffered()).use { jar ->
            for ((tag, parent) in mapOf("service" to "android.app.Service", "receiver" to "android.content.BroadcastReceiver")) {
                for (component in declarations.elements(tag)) {
                    val name = component.getAttribute("android:name")
                    val type = checkNotNull(types[name]) { "$name is missing from the ICCOA dex" }
                    val base = type.getAttribute("extends")
                    check(base == parent && type.getAttribute("visibility") == "public" &&
                        type.getAttribute("abstract") == "false" && type.elements("constructor").any {
                            it.getAttribute("visibility") == "public" && it.elements("parameter").none()
                        }) { "$name must be a concrete public $parent with a public no-argument constructor" }

                    val internalName = name.replace('.', '/')
                    val superName = base.replace('.', '/')
                    val writer = ClassWriter(0)
                    writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER, internalName, null, superName, null)
                    with(writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null)) {
                        visitCode()
                        visitVarInsn(Opcodes.ALOAD, 0)
                        visitMethodInsn(Opcodes.INVOKESPECIAL, superName, "<init>", "()V", false)
                        visitInsn(Opcodes.RETURN)
                        visitMaxs(1, 1)
                        visitEnd()
                    }
                    writer.visitEnd()
                    jar.putNextEntry(ZipEntry("$internalName.class").apply { time = 0 })
                    jar.write(writer.toByteArray())
                    jar.closeEntry()
                }
            }
        }
    }
}

androidComponents.onVariants { variant ->
    if (variant.buildType == "release" || standaloneDebug) {
        // The CarLink components live in the optional SDK dex, never in :common.
        // Use exactly the same variants and file check as the APK injection task.
        localIccoaSdkDir?.resolve("icar-sdk.dex")?.takeIf { it.isFile }?.let { sdkDex ->
            val overlay = "src/iccoa/AndroidManifest.xml"
            variant.sources.manifests.addStaticManifestFile(overlay)
            val toolName = if (File.separatorChar == '\\') "dexdump.exe" else "dexdump"
            val tool = androidComponents.sdkComponents.sdkDirectory.map {
                it.file("build-tools/${android.buildToolsVersion}/$toolName")
            }
            val api = tasks.register<IccoaComponentApi>("extract${variant.name.replaceFirstChar { it.uppercase() }}IccoaApi") {
                dex.set(sdkDex)
                manifest.set(layout.projectDirectory.file(overlay))
                dexDump.set(tool)
                outputJar.set(layout.buildDirectory.file("iccoa/${variant.name}/components.jar"))
            }
            dependencies.add("${variant.name}CompileOnly", files(api.flatMap { it.outputJar }))
        }
        val prepare = tasks.register<PrepareRuntimeAssets>("prepare${variant.name.replaceFirstChar { it.uppercase() }}RuntimeAssets") {
            localAuthenticationAssets?.let { root ->
                mfi.from(root.resolve("offline-mfi/identity.pk8"), root.resolve("offline-mfi/certificate.p7b"))
            }
            localOpenHcIdentityDir?.resolve("openhc-identity.json")?.takeIf { it.isFile }?.let { openHc.from(it) }
        }
        variant.sources.assets?.addGeneratedSourceDirectory(prepare, PrepareRuntimeAssets::outputDir)
    }
}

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
        versionCode = 176
        versionName = "0.4.18"

    }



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
val credentialAssets = files(listOf("main", "debug", "release").map { file("src/$it/assets") }.map { directory ->
    fileTree(directory) {
        include("**/offline-mfi/**", "**/openhc-identity.json", "**/icar-sdk.dex",
            "**/*.pk8", "**/*.p7b", "**/*.key", "**/*.pem", "**/*.p12",
            "**/*.pfx", "**/*.jks", "**/*.keystore")
    }
})
val rejectBundledCredentials by tasks.registering {
    group = "verification"
    description = "Reject unexpected credential files in APK assets."
    val filesToCheck = credentialAssets
    inputs.files(filesToCheck)
    doLast {
        val unexpected = filesToCheck.files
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
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(verifyStandaloneAuthentication) }
if (standaloneDebug) tasks.matching { it.name == "preDebugBuild" }.configureEach { dependsOn(verifyStandaloneAuthentication) }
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

// Automatic post-build ICCOA CarLink DEX/SO injector and re-signer (supports both debug and release signing).
fun registerInjectIccoaDexTask(taskName: String, variantDir: String, isReleaseVariant: Boolean) =
    tasks.register(taskName) {
        group = "build"
        description = "Injects local icar-sdk.dex and arm64-v8a/*.so into $variantDir APKs and re-signs them"
        notCompatibleWithConfigurationCache("Modifies APK zip and executes external zipalign/apksigner tools post build")
        onlyIf { localIccoaSdkDir != null && localIccoaSdkDir.resolve("icar-sdk.dex").isFile }
        doLast {
            val sdkDir = localIccoaSdkDir ?: return@doLast
            val dexFile = sdkDir.resolve("icar-sdk.dex")
            if (!dexFile.isFile) return@doLast
            val dexBytes = dexFile.readBytes()

            val targetDir = layout.buildDirectory.dir("outputs/apk/$variantDir").get().asFile
            val apks = (targetDir.listFiles() ?: emptyArray())
                .filter { it.isFile && it.name.endsWith(".apk") && !it.name.endsWith("-injected.apk") && !it.name.endsWith("-aligned.apk") }

            if (apks.isEmpty()) {
                logger.warn("$taskName: No APKs found in $targetDir")
                return@doLast
            }

            val androidSdkDir = localProperties.getProperty("sdk.dir")?.let { file(it) }
                ?: (System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT"))?.let { file(it) }
                ?: file(System.getProperty("user.home")).resolve("AppData/Local/Android/Sdk")
            val buildToolsDir = androidSdkDir.resolve("build-tools").listFiles()
                ?.filter { it.isDirectory && it.resolve("lib/apksigner.jar").isFile }
                ?.maxByOrNull { it.name }
            val zipalignBin = buildToolsDir?.let { bt ->
                listOf(bt.resolve("zipalign.exe"), bt.resolve("zipalign")).firstOrNull { it.isFile }
            } ?: throw GradleException("Cannot find zipalign in $buildToolsDir")
            val apksignerJar = buildToolsDir.resolve("lib/apksigner.jar")

            val signArgs = if (isReleaseVariant) {
                val rel = android.signingConfigs.getByName("release")
                val ksFile = rel.storeFile
                val ksPass = rel.storePassword
                val ksAlias = rel.keyAlias
                val kPass = rel.keyPassword
                check(ksFile != null && ksFile.isFile && !ksPass.isNullOrBlank() && !ksAlias.isNullOrBlank() && !kPass.isNullOrBlank()) {
                    "$taskName requires valid release signing credentials (ANDROID_KEYSTORE_PATH / ANDROID_KEY*)."
                }
                listOf(
                    "--ks", ksFile.absolutePath,
                    "--ks-key-alias", ksAlias,
                    "--ks-pass", "pass:$ksPass",
                    "--key-pass", "pass:$kPass",
                    "--v1-signing-enabled", "true",
                    "--v2-signing-enabled", "true",
                    "--v3-signing-enabled", "true",
                )
            } else {
                val debugKeystore = file(System.getProperty("user.home")).resolve(".android/debug.keystore")
                if (debugKeystore.isFile) {
                    listOf(
                        "--ks", debugKeystore.absolutePath,
                        "--ks-key-alias", "androiddebugkey",
                        "--ks-pass", "pass:android",
                        "--key-pass", "pass:android",
                    )
                } else null
            }

            val soDir = sdkDir.resolve("arm64-v8a")
            val extraSoFiles = if (soDir.isDirectory) {
                soDir.listFiles()?.filter { it.isFile && it.extension == "so" }.orEmpty()
            } else emptyList()
            val extraSoEntryNames = extraSoFiles.map { "lib/arm64-v8a/${it.name}" }.toSet()

            apks.forEach { apk ->
                val base = apk.name.removeSuffix(".apk")
                val tmpInjected = File(apk.parentFile, "$base-injected.apk")
                val tmpAligned = File(apk.parentFile, "$base-aligned.apk")

                ZipFile(apk).use { zin ->
                    val entries = zin.entries().toList()
                    // Idempotency: strip stale identical injected copies
                    val staleCopies = entries.filter { e ->
                        e.name.matches(Regex("classes\\d+\\.dex")) &&
                            e.size == dexBytes.size.toLong() &&
                            zin.getInputStream(e).readBytes().contentEquals(dexBytes)
                    }.map { it.name }.toSet()
                    if (staleCopies.isNotEmpty()) {
                        logger.lifecycle(">>> [${apk.name}] Removing stale injected copy: ${staleCopies.joinToString()}")
                    }
                    val kept = entries.filter { it.name !in staleCopies && it.name !in extraSoEntryNames }
                    val existing = kept.map { it.name }.toSet()
                    var n = 2
                    while (existing.contains("classes$n.dex")) n++
                    val nextDexName = "classes$n.dex"

                    tmpInjected.outputStream().buffered().let { bos ->
                        ZipOutputStream(bos).use { zout ->
                            for (e in kept) {
                                val fn = e.name
                                if (fn.startsWith("META-INF/") && (
                                    fn.endsWith(".RSA") || fn.endsWith(".SF") || fn.endsWith(".MF") ||
                                    fn.endsWith(".DSA") || fn.endsWith(".EC")
                                )) continue
                                val data = zin.getInputStream(e).readBytes()
                                val ne = ZipEntry(fn)
                                ne.method = e.method
                                ne.size = e.size
                                ne.crc = e.crc
                                ne.time = e.time
                                if (e.method == ZipEntry.STORED) ne.compressedSize = e.size
                                zout.putNextEntry(ne)
                                zout.write(data)
                            }
                            val de = ZipEntry(nextDexName)
                            de.method = ZipEntry.DEFLATED
                            zout.putNextEntry(de)
                            zout.write(dexBytes)
                            zout.closeEntry()

                            extraSoFiles.forEach { soFile ->
                                val soEntry = ZipEntry("lib/arm64-v8a/${soFile.name}")
                                soEntry.method = ZipEntry.DEFLATED
                                zout.putNextEntry(soEntry)
                                soFile.inputStream().use { it.copyTo(zout) }
                                zout.closeEntry()
                            }
                        }
                    }
                    logger.lifecycle(">>> [${apk.name}] Injected $nextDexName (${dexFile.length()} bytes)")
                }

                // zipalign
                val alignProc = ProcessBuilder(zipalignBin.absolutePath, "-P", "16", "-f", "4", tmpInjected.absolutePath, tmpAligned.absolutePath).inheritIO().start()
                val alignExit = alignProc.waitFor()
                check(alignExit == 0) { "zipalign failed with exit code $alignExit" }

                // re-sign
                if (signArgs != null) {
                    val signCmd = listOf("java", "-jar", apksignerJar.absolutePath, "sign") +
                        signArgs + listOf("--out", apk.absolutePath, tmpAligned.absolutePath)
                    val signProc = ProcessBuilder(signCmd).inheritIO().start()
                    val signExit = signProc.waitFor()
                    check(signExit == 0) { "apksigner failed with exit code $signExit" }
                    logger.lifecycle(">>> Injected and re-signed (${if (isReleaseVariant) "release" else "debug"}) ${apk.absolutePath}")
                } else {
                    logger.warn(">>> debug.keystore not found; leaving aligned APK")
                    tmpAligned.copyTo(apk, overwrite = true)
                }
                tmpInjected.delete()
                tmpAligned.delete()
            }
        }
    }

val injectIccoaDexDebug = registerInjectIccoaDexTask("injectIccoaDexDebug", "debug", isReleaseVariant = false)
val injectIccoaDexRelease = registerInjectIccoaDexTask("injectIccoaDexRelease", "release", isReleaseVariant = true)

afterEvaluate {
    if (standaloneDebug) tasks.matching {
        it.name in setOf("assembleDebug", "assembleStandaloneDebug")
    }.configureEach { finalizedBy(injectIccoaDexDebug) }

    tasks.matching {
        it.name in setOf("assembleRelease", "assembleStandaloneRelease")
    }.configureEach { finalizedBy(injectIccoaDexRelease) }
}
