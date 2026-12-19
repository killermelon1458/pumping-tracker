import com.android.build.api.artifact.SingleArtifact
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.X509Certificate

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

// Environment-only signing: no credentials or keystore files belong in this repository.
val releaseSigningEnvironment = listOf(
    "PUMPING_KEYSTORE_FILE", "PUMPING_KEY_ALIAS",
    "PUMPING_KEYSTORE_PASSWORD", "PUMPING_KEY_PASSWORD",
).associateWith { providers.environmentVariable(it).orNull }
val releaseKeystore = releaseSigningEnvironment["PUMPING_KEYSTORE_FILE"]?.takeIf { it.isNotBlank() }?.let(::File)
val repositoryDirectory = rootDir.canonicalFile.toPath()
val engineeringAnalytics = providers.gradleProperty("pumpingEngineeringAnalytics").map { it.toBooleanStrict() }.orElse(false).get()
val releaseChannel = providers.gradleProperty("pumpingReleaseChannel").orElse("beta").get()
require(releaseChannel in setOf("beta", "stable")) { "pumpingReleaseChannel must be beta or stable." }

val validateReleaseCredentials = tasks.register("validateReleaseCredentials") {
    group = "verification"
    description = "Require an external permanent release key; never fall back to debug signing."
    notCompatibleWithConfigurationCache("Release credentials must not be serialized into a project configuration cache.")
    doLast {
        val missing = releaseSigningEnvironment.filterValues { it.isNullOrBlank() }.keys
        if (missing.isNotEmpty()) throw GradleException(
            "Release signing is not configured. Set the external signing environment variables: " +
                missing.joinToString(", ") + ". See RELEASE_SIGNING.md. No release APK was produced."
        )
        val path = requireNotNull(releaseKeystore)
        if (!path.isAbsolute || !path.isFile || !path.canRead())
            throw GradleException("PUMPING_KEYSTORE_FILE must be an absolute path to a readable external keystore.")
        if (path.canonicalFile.toPath().startsWith(repositoryDirectory))
            throw GradleException("The permanent release keystore must be outside the Git repository, including ignored directories.")
        val alias = requireNotNull(releaseSigningEnvironment["PUMPING_KEY_ALIAS"])
        if (alias.equals("androiddebugkey", ignoreCase = true))
            throw GradleException("Android's development/debug key cannot sign a public release.")
        val certificate = try {
            val keys = KeyStore.getInstance(path, requireNotNull(releaseSigningEnvironment["PUMPING_KEYSTORE_PASSWORD"]).toCharArray())
            if (!keys.isKeyEntry(alias) || keys.getKey(alias, requireNotNull(releaseSigningEnvironment["PUMPING_KEY_PASSWORD"]).toCharArray()) !is PrivateKey)
                throw IllegalArgumentException()
            keys.getCertificate(alias) as X509Certificate
        } catch (_: Exception) {
            // Do not expose passwords, provider exception details or key material in logs.
            throw GradleException("Cannot unlock the release keystore/private key. Check the path, alias and both signing passwords.")
        }
        if (certificate.subjectX500Principal.name.contains("CN=Android Debug", ignoreCase = true))
            throw GradleException("Android's development/debug certificate cannot sign a public release.")
        certificate.checkValidity()
    }
}

val arqsRepository = providers.gradleProperty("pumpingArqsRepository").orNull
if (arqsRepository != null) {
    val artifact = file(arqsRepository).resolve("us/voidpoint/arqs/arqs-kotlin/0.1.1")
    val expected = mapOf(
        "jar" to "ecdc8244542e8f57d36e408fe38718f7632a8173b0e08041614dc8fb1a5928a0",
        "pom" to "f95d2b7f137e680338e3b9fd1a0cf1bcb2a15a309d67114cd9816811e04df6f0",
        "module" to "5d4419a25fc3c50cef26b13bc505377059a7194aa4a753a08606889fc952754a",
    )
    for ((extension, digest) in expected) {
        val input = artifact.resolve("arqs-kotlin-0.1.1.$extension")
        require(input.isFile && MessageDigest.getInstance("SHA-256").digest(input.readBytes())
            .joinToString("") { "%02x".format(it) } == digest) {
            "The optional ARQS repository does not contain the pinned hardened 0.1.1 artifact."
        }
    }
}

// GUI development application: an opt-in, independently installable debug identity for the GUI track.
// Only the debug build type changes; production and the primary .debug identity are unaffected.
val guiDevelopment = providers.gradleProperty("pumpingGuiDevelopment").map { it.toBooleanStrict() }.orElse(false).get()
val guiVersion = providers.gradleProperty("pumpingGuiVersion").orNull
val guiVersionCode = providers.gradleProperty("pumpingGuiVersionCode").orNull
if (guiDevelopment) {
    require(guiVersion != null && guiVersion.matches(Regex("\\d+\\.\\d+\\.\\d+")) && guiVersionCode?.toIntOrNull()?.let { it > 0 } == true) {
        "pumpingGuiDevelopment requires pumpingGuiVersion (MAJOR.MINOR.REVISION) and a positive pumpingGuiVersionCode."
    }
}

// Experimental transport and Keystore integration use the frozen upstream V1 review checkpoint.
val securePreviewRepo = providers.gradleProperty("pumpingSecurePreviewRepository").orNull
if (securePreviewRepo != null) {
    val pinned = mapOf(
        "core.jar" to "9d543eab5dd20c2d6172e960a1bbf097176b976cdda5d60e76b3431f3f9e7edc",
        "core.pom" to "88f7990417d34e1b3d2ef8809e1b1bced9551737b1998da1e3d4334d38c6a279",
        "core.module" to "05f41d76fb63d5892bdb44c35bcceb500daf90cc7b0e65a893f95a8db5f1dbb6",
        "android.aar" to "395d5ec115b9fe0fc1fd86872130bc23407afe6ef76342a47808e0a281618498",
        "android.pom" to "28944eed2105f3061e49876a965ed07004844557d02cc7d9a99ac95fddb119bb",
        "android.module" to "0699f5637886d79cec2d9dc0802b66958c283fadf1f92dc03e90b20b015abd27",
    )
    for ((key, digest) in pinned) {
        val module = "arqs-e2ee-${key.substringBefore('.')}"
        val input = file(securePreviewRepo).resolve("us/voidpoint/arqs/$module/0.2.0-dev.2/$module-0.2.0-dev.2.${key.substringAfter('.')}")
        require(input.isFile && MessageDigest.getInstance("SHA-256").digest(input.readBytes())
            .joinToString("") { "%02x".format(it) } == digest) {
            "Secure preview requires the pinned ARQS E2EE checkpoint cf002c5."
        }
    }
}

android {
    namespace = "app.pumping"
    compileSdk = 37
    buildToolsVersion = "36.1.0"
    defaultConfig {
        applicationId = "dev.killermelon1458.pumping"
        minSdk = 26
        targetSdk = 36
        versionCode = providers.gradleProperty("pumpingVersionCode").get().toInt()
        versionName = providers.gradleProperty("pumpingVersion").get()
        buildConfigField("boolean", "SYNTHETIC_SYNC", "false")
        buildConfigField("String", "BUILD_TRACK", "\"\"")
        buildConfigField("boolean", "TRACKING_SYNC", (securePreviewRepo != null && arqsRepository != null).toString())
        // Persisted fixtures require a deliberate build choice for dedicated test devices.
        testInstrumentationRunner = if (providers.gradleProperty("pumpingTrackingQualification").orNull == "true")
            "app.pumping.TrackingQualificationRunner" else "app.pumping.SyntheticTestRunner"
    }
    signingConfigs {
        create("release") {
            storeFile = releaseKeystore
            keyAlias = releaseSigningEnvironment["PUMPING_KEY_ALIAS"]
            storePassword = releaseSigningEnvironment["PUMPING_KEYSTORE_PASSWORD"]
            keyPassword = releaseSigningEnvironment["PUMPING_KEY_PASSWORD"]
        }
    }
    buildTypes {
        getByName("debug") {
            applicationIdSuffix = if (guiDevelopment) ".gui" else ".debug"
            versionNameSuffix = if (guiDevelopment) "-gui" else "-dev"
            if (guiDevelopment) buildConfigField("String", "BUILD_TRACK", "\"GUI development build\"")
            // GUI design laboratory: build-time product palette (pink, blue or teal). GUI identity only.
            if (guiDevelopment) buildConfigField("String", "LAB_PRODUCT_PALETTE",
                "\"${providers.gradleProperty("pumpingGuiPalette").orElse("pink").get()}\"")
            buildConfigField("boolean", "CONNECTION_ANALYTICS", "true")
            buildConfigField("boolean", "SYNTHETIC_SYNC", (securePreviewRepo != null).toString())
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
        }
        getByName("release") {
            versionNameSuffix = if (releaseChannel == "beta") "-beta" else ""
            buildConfigField("boolean", "CONNECTION_ANALYTICS", engineeringAnalytics.toString())
            isDebuggable = false
            isJniDebuggable = false
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("release")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Visual regression (docs/gui/VISUAL_REGRESSION.md): references are recorded only on explicit request,
        // `-PvisualRecord=true`; the normal check never rewrites them.
        unitTests.all { it.systemProperty("visual.record", providers.gradleProperty("visualRecord").orElse("false").get()) }
    }
    // The GUI design laboratory exists only in the GUI identity's debug build. Every other debug and every
    // release build compiles a stub that reports it unavailable, so no route, gear or lab code is present.
    sourceSets.getByName("debug").kotlin.directories += if (guiDevelopment) "src/guiLab/java" else "src/noGuiLab/java"
    sourceSets.getByName("release").kotlin.directories += "src/noGuiLab/java"
    // Synthetic owner testing scenarios (docs/gui/SYNTHETIC_SCENARIOS.md): real screens over isolated stores, so kept
    // apart from the design lab, whose sources reach nothing real. GUI debug only; elsewhere a stub.
    sourceSets.getByName("debug").kotlin.directories += if (guiDevelopment) "src/guiScenario/java" else "src/noGuiScenario/java"
    sourceSets.getByName("release").kotlin.directories += "src/noGuiScenario/java"
    if (guiDevelopment) {
        sourceSets.getByName("testDebug").kotlin.directories += "src/guiLabTest/java"
        sourceSets.getByName("androidTest").kotlin.directories += "src/guiLabAndroidTest/java"
    }
    if (securePreviewRepo != null) {
        sourceSets.getByName("debug").kotlin.directories += listOf("src/securePreview/java", "src/syncRuntime/java")
        sourceSets.getByName("debug").manifest.srcFile("src/securePreview/AndroidManifest.xml")
        sourceSets.getByName("androidTest").kotlin.directories += "src/securePreviewAndroidTest/java"
    }
    if (arqsRepository != null && securePreviewRepo != null) {
        sourceSets.getByName("debug").kotlin.directories += "src/secureRelay/java"
        sourceSets.getByName("release").manifest.srcFile("src/syncRuntime/AndroidManifest.xml")
        sourceSets.getByName("release").kotlin.directories += listOf("src/syncRuntime/java", "src/secureRelay/java", "src/arqsTransport/java")
        sourceSets.getByName("androidTest").kotlin.directories += "src/secureRelayAndroidTest/java"
        sourceSets.getByName("testDebug").kotlin.directories += "src/syncRuntimeUnitTest/java"
        sourceSets.maybeCreate("testRelease").kotlin.directories += "src/syncRuntimeUnitTest/java"
    } else if (securePreviewRepo != null) {
        sourceSets.getByName("debug").kotlin.directories += "src/noSecureRelay/java"
    }
    if (arqsRepository != null) {
        sourceSets.getByName("debug").kotlin.directories += "src/arqsTransport/java"
        sourceSets.getByName("testDebug").kotlin.directories += "src/arqsTransportTest/java"
    }
}

// AGP enables host tests for debug by default; exercise the same suite against release code too.
androidComponents.beforeVariants(androidComponents.selector().withBuildType("release")) { variant ->
    variant.hostTests.values.forEach { host ->
        if (host.type == "UnitTest") host.enable = true
    }
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

val composeBom = "2026.09.00"
val material3 = "1.5.0"

dependencies {
    // Compose 1.12.1 (BOM 2026.09.00) with stable Material 3 1.5.0 (Expressive components). Compose 1.13 (BOM
    // 2026.11.01+) is not used: its AARs require compileSdk 37.1, which is not installed. material3 1.5.0 itself
    // requires compileSdk 37 / AGP 9.1 and declares foundation >= 1.12.0. Library minSdk is 23-24 (app keeps 26).
    implementation(platform("androidx.compose:compose-bom:$composeBom"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3:$material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.2")
    implementation("androidx.room:room-runtime:2.7.2")
    implementation("androidx.room:room-ktx:2.7.2")
    ksp("androidx.room:room-compiler:2.7.2")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    testImplementation("junit:junit:4.13.2")
    if (guiDevelopment) {
        add("testDebugImplementation", platform("androidx.compose:compose-bom:$composeBom"))
        add("testDebugImplementation", "androidx.compose.ui:ui-test-junit4")
        // Align with the versions the instrumented tests already use (offline cache; no new downloads).
        add("testDebugImplementation", "androidx.test.ext:junit:1.3.0")
        add("testDebugImplementation", "androidx.test.espresso:espresso-core:3.7.0")
    }
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:$composeBom"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    if (securePreviewRepo != null) {
        debugImplementation("us.voidpoint.arqs:arqs-e2ee-android:0.2.0-dev.2")
        debugImplementation("com.journeyapps:zxing-android-embedded:4.3.0")
        if (arqsRepository != null) {
            releaseImplementation("us.voidpoint.arqs:arqs-e2ee-android:0.2.0-dev.2")
            releaseImplementation("com.journeyapps:zxing-android-embedded:4.3.0")
        }
        modules {
            module("com.google.crypto.tink:tink") {
                replacedBy("com.google.crypto.tink:tink-android", "Android E2EE must use the Android Tink provider")
            }
        }
    }
    if (arqsRepository != null) {
        debugImplementation("us.voidpoint.arqs:arqs-kotlin:0.1.1")
        if (securePreviewRepo != null) releaseImplementation("us.voidpoint.arqs:arqs-kotlin:0.1.1")
        add("testDebugImplementation", "com.squareup.okhttp3:mockwebserver:4.12.0")
        add("testDebugImplementation", "com.squareup.okhttp3:okhttp-tls:4.12.0")
    }
}

// Keep unsigned compilation/lint/unit tests available, but gate every release packaging path.
tasks.configureEach {
    if (name in setOf("validateSigningRelease", "packageRelease", "packageReleaseBundle",
            "signReleaseBundle", "assembleRelease", "bundleRelease", "installRelease")) {
        dependsOn(validateReleaseCredentials)
    }
}

// Staging is part of assemble, and consumes AGP's completed APK artifact (not a guessed path).
androidComponents.onVariants { variant ->
    if (guiDevelopment && variant.buildType == "debug") {
        // Independent revision/code line for the GUI identity, and its launcher label overlay.
        variant.outputs.forEach {
            it.versionName.set("$guiVersion-gui")
            it.versionCode.set(requireNotNull(guiVersionCode).toInt())
        }
        variant.sources.manifests.addStaticManifestFile("src/gui/AndroidManifest.xml")
        // Synthetic scenario chooser and its separate-process host (docs/gui/SYNTHETIC_SCENARIOS.md).
        variant.sources.manifests.addStaticManifestFile("src/guiScenario/AndroidManifest.xml")
    }
    val capitalized = variant.name.replaceFirstChar { it.uppercase() }
    val apkDirectory = variant.artifacts.get(SingleArtifact.APK)
    val loader = variant.artifacts.getBuiltArtifactsLoader()
    val output = variant.outputs.single()
    val versionName = output.versionName
    val versionCode = output.versionCode
    val applicationId = variant.applicationId
    val sdkDirectory = androidComponents.sdkComponents.sdkDirectory
    val stagingScript = rootProject.file("tools/stage_apk.py")
    val channel = requireNotNull(variant.buildType)
    val stagingDirectory = rootProject.file(if (channel == "debug") "dev-builds" else "test-builds")
    val stage = tasks.register("stage${capitalized}Apk") {
        group = "build"
        description = "Verify and stage ${variant.name} as Pumping-<variant versionName>.apk"
        notCompatibleWithConfigurationCache("Staging verifies shared local artifacts and version collisions on every invocation.")
        inputs.dir(apkDirectory)
        inputs.files(stagingScript, rootProject.file("tools/prepare_beta_release.py"))
        outputs.upToDateWhen { false }
        if (channel == "release") dependsOn(validateReleaseCredentials)
        doLast {
            val artifacts = loader.load(apkDirectory.get())
                ?: throw GradleException("Cannot read completed APK output metadata for $capitalized.")
            val apk = artifacts.elements.singleOrNull()
                ?: throw GradleException("Expected one universal APK; split APK staging requires explicit handling.")
            val process = ProcessBuilder(
                "python3", stagingScript.absolutePath,
                "--apk", apk.outputFile,
                "--version-name", versionName.get(),
                "--version-code", versionCode.get().toString(),
                "--application-id", applicationId.get(),
                "--channel", channel,
                "--sdk", sdkDirectory.get().asFile.absolutePath,
                "--output", stagingDirectory.absolutePath,
            ).redirectErrorStream(true).start()
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { logger.lifecycle(it) }
            }
            if (process.waitFor() != 0) throw GradleException("APK verification/staging failed; see the message above.")
        }
    }
    tasks.configureEach {
        if (name == "assemble$capitalized") dependsOn(stage)
    }
}
