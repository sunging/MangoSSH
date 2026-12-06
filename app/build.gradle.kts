import java.io.File
import website.sung.build.GenerateAppBuildInfo
import website.sung.build.GitBuildRevision
import website.sung.build.MoshBuild
import website.sung.build.TsnetBuild
import website.sung.build.NativeTask
import website.sung.build.NativeSettings
import website.sung.build.NativeInputs

plugins {
    id("mangossh.native-tools")
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// version.txt is the only source of truth for Android and GitHub releases.
// Keep this parser deliberately strict so an invalid release cannot reach a
// signed APK, GitHub Release, or F-Droid build with ambiguous version data.
val appVersionRegularFile = rootProject.layout.projectDirectory.file("version.txt")
val appVersionFile = appVersionRegularFile.asFile
require(appVersionFile.isFile) {
    "Missing version.txt at the repository root"
}
val appVersionName = providers.fileContents(appVersionRegularFile).asText.get().trim()
val appVersionMatch = Regex("""^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)$""")
    .matchEntire(appVersionName)
    ?: error(
        "Invalid version in version.txt: '$appVersionName'. " +
            "Expected stable MAJOR.MINOR.PATCH SemVer, for example 1.4.2.",
    )
val appVersionMajor = appVersionMatch.groupValues[1].toLongOrNull()
    ?: error("Version major component is too large: ${appVersionMatch.groupValues[1]}")
val appVersionMinor = appVersionMatch.groupValues[2].toLongOrNull()
    ?: error("Version minor component is too large: ${appVersionMatch.groupValues[2]}")
val appVersionPatch = appVersionMatch.groupValues[3].toLongOrNull()
    ?: error("Version patch component is too large: ${appVersionMatch.groupValues[3]}")
require(appVersionMajor <= 2_100L) {
    "Version major component must be between 0 and 2100"
}
require(appVersionMinor <= 999L) {
    "Version minor component must be between 0 and 999"
}
require(appVersionPatch <= 999L) {
    "Version patch component must be between 0 and 999"
}
val derivedVersionCodeLong =
    appVersionMajor * 1_000_000L + appVersionMinor * 1_000L + appVersionPatch
require(derivedVersionCodeLong in 1L..2_100_000_000L) {
    "Calculated Android versionCode is out of range: $derivedVersionCodeLong"
}
val appVersionCode = derivedVersionCodeLong.toInt()
val appVersionCodeRegularFile = rootProject.layout.projectDirectory.file("version-code.txt")
val appVersionCodeFile = appVersionCodeRegularFile.asFile
require(appVersionCodeFile.isFile) {
    "Missing version-code.txt at the repository root"
}
val declaredVersionCode = providers.fileContents(appVersionCodeRegularFile).asText.get().trim()
    .toIntOrNull()
    ?: error("Invalid integer in version-code.txt")
require(declaredVersionCode == appVersionCode) {
    "version-code.txt contains $declaredVersionCode, but version.txt '$appVersionName' " +
        "derives versionCode $appVersionCode"
}

// Consume the ValueSource during configuration so HEAD is rechecked before a
// configuration-cache entry is reused. An explicit SHA also supports archives
// without .git, while leaving the package version and upgrade rules untouched.
val appBuildRevision = providers.gradleProperty("mangosshBuildRevision")
    .map { GitBuildRevision.validateOverride(it) }
    .orElse(providers.of(GitBuildRevision::class) {
        parameters.rootDirectory.set(rootProject.layout.projectDirectory)
    })
    .get()
    .take(12)

// The Tailscale version actually linked into the embedded tsnet bridge, read
// straight from go.mod and cross-checked against native/toolchains.json and
// go.sum so Settings can never drift from the source gomobile compiles.
val tsnetGoModFile =
    rootProject.layout.projectDirectory.file("native/tsnetbridge/go.mod")
val tsnetGoModText = providers.fileContents(tsnetGoModFile).asText.get()
val tailscaleRequireMatch = Regex("""(?m)^\s*(?:require\s+)?tailscale\.com\s+v(\d+\.\d+\.\d+)\s*$""")
    .find(tsnetGoModText)
    ?: error("native/tsnetbridge/go.mod does not pin tailscale.com")
val embeddedTailscaleVersion = tailscaleRequireMatch.groupValues[1]
val tsnetGoSumText = providers.fileContents(
    rootProject.layout.projectDirectory.file("native/tsnetbridge/go.sum"),
).asText.get()
require(
    tsnetGoSumText.lineSequence().any { it.startsWith("tailscale.com v$embeddedTailscaleVersion ") },
) {
    "native/tsnetbridge/go.sum does not lock tailscale.com v$embeddedTailscaleVersion"
}

val nativeConfig = NativeSettings.read(rootProject.projectDir)
@Suppress("UNCHECKED_CAST")
val tsnetToolchainConfig = nativeConfig["tsnet"] as Map<String, Any?>
require(tsnetToolchainConfig["tailscaleVersion"]?.toString() == "v$embeddedTailscaleVersion") {
    "native/toolchains.json tsnet.tailscaleVersion does not match go.mod v$embeddedTailscaleVersion"
}
val nativeAbis = NativeSettings.abis(project)
val nativeSourceMode = providers.gradleProperty("mangosshNativeSourceMode").orElse("locked")
val androidSdkPath = androidComponents.sdkComponents.sdkDirectory.get().asFile.absolutePath
val nativeNdk = NativeSettings.ndk(project, file(androidSdkPath))

fun NativeTask.configureNativeInputs() {
    rootDirectory.set(rootProject.layout.projectDirectory)
    stateDirectory.set(rootProject.layout.buildDirectory.dir("native"))
    // Optional per-developer override, normally in ~/.gradle/gradle.properties.
    hostStateDirectory.set(providers.gradleProperty("mangosshNativeStateDir"))
    abis.set(nativeAbis)
    sourceMode.set(nativeSourceMode)
    offline.set(providers.gradleProperty("mangosshOfflineBuild").map { it.toBoolean() }.orElse(true))
    // Opt out of Gradle UP-TO-DATE skipping, e.g. after upgrading a WSL toolchain in place.
    alwaysRun.set(providers.gradleProperty("mangosshNativeAlwaysRun").map { it.toBoolean() }.orElse(false))
    val names = listOf(
        "MANGOSSH_MOSH_DEPS_DIR", "MANGOSSH_GO_ROOT", "MANGOSSH_GO_MOD_CACHE", "ANDROID_NDK_HOME",
        "MANGOSSH_ABI_BUILD_JOBS", "MANGOSSH_ABI_PARALLELISM",
        "MANGOSSH_LINUX_JAVA_HOME", "MANGOSSH_LINUX_SDK_HOME", "MANGOSSH_LINUX_NDK_HOME",
    )
    buildEnvironment.set(names.associateWith { providers.environmentVariable(it).orNull.orEmpty() } + mapOf(
        "ANDROID_HOME" to androidSdkPath,
        "ANDROID_NDK_HOME" to nativeNdk.directory(),
        "JAVA_HOME" to System.getProperty("java.home"),
    ))
    sourceInputs.from(NativeInputs.common(rootProject))
}

val buildMosh = tasks.register<MoshBuild>("buildMosh") {
    group = "build"
    description = "Builds and verifies Mosh from pinned local sources."
    configureNativeInputs()
    sourceInputs.from(NativeInputs.mosh(rootProject))
    // Explicit locations override AGP's generated-source convention, so Gradle,
    // the standalone CLI and tools/install-mosh-assets.sh share one layout.
    jniDirectory.set(layout.buildDirectory.dir("generated/native/mosh/jniLibs"))
    assetsDirectory.set(layout.buildDirectory.dir("generated/native/mosh/assets"))
    symbolsDirectory.set(layout.buildDirectory.dir("generated/native/mosh/symbols"))
    manifestFile.set(layout.buildDirectory.file("generated/native/mosh/manifest.json"))
}

val buildEmbeddedTsnetAar = tasks.register<TsnetBuild>("buildEmbeddedTsnetAar") {
    group = "build"
    description = "Builds the vendored tsnet bridge for the requested ABIs."
    configureNativeInputs()
    sourceInputs.from(NativeInputs.tsnet(rootProject))
    outputDirectory.set(layout.buildDirectory.dir("generated/tsnet"))
}
val embeddedTsnetAar = buildEmbeddedTsnetAar.flatMap { it.outputDirectory.file("mangossh-tsnet.aar") }

val verifyReleaseNativeInputs = tasks.register("verifyReleaseNativeInputs") {
    group = "verification"
    val mode = nativeSourceMode
    val selected = nativeAbis.toList()
    val supported = (nativeConfig["abis"] as List<*>).map { it.toString() }
    inputs.property("sourceMode", mode)
    inputs.property("abis", selected)
    doLast {
        require(mode.get() == "locked") { "Release builds require locked native sources" }
        require(selected == supported) { "Release builds require all four native ABIs" }
    }
}

// AGP still packages src/<sourceSet>/jniLibs and assets, so a binary left there
// by the old scripts would silently replace or collide with the generated one.
val nativeSourceLeftovers = fileTree("src") {
    include("*/jniLibs/**", "*/assets/mosh/terminfo.zip")
}
val verifyNoNativeSourceBinaries = tasks.register("verifyNoNativeSourceBinaries") {
    group = "verification"
    description = "Rejects native binaries or terminfo placed in app source sets."
    val leftovers = nativeSourceLeftovers
    val appDir = projectDir
    inputs.files(leftovers)
    doLast {
        val found = leftovers.files.map { it.relativeTo(appDir).invariantSeparatorsPath }.sorted()
        require(found.isEmpty()) {
            "Remove native outputs from app source sets; Gradle generates them: ${found.joinToString()}"
        }
    }
}

// Release credentials are intentionally injected only by CI. Local release
// builds remain unsigned unless every required environment variable is supplied,
// which prevents a developer workstation from accidentally depending on secrets.
val releaseStorePath = providers.environmentVariable("MANGOSSH_RELEASE_STORE_FILE").orNull
val releaseStorePassword = providers.environmentVariable("MANGOSSH_RELEASE_STORE_PASSWORD").orNull
val releaseKeyAlias = providers.environmentVariable("MANGOSSH_RELEASE_KEY_ALIAS").orNull
val releaseKeyPassword = providers.environmentVariable("MANGOSSH_RELEASE_KEY_PASSWORD").orNull
val hasReleaseSigning = listOf(
    releaseStorePath,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword,
).all { !it.isNullOrBlank() }

android {
    // Match the native build scripts when Gradle strips and packages their libraries.
    ndkVersion = nativeConfig["ndk"].toString()
    nativeNdk.agpPath()?.let { ndkPath = it }
    namespace = "website.sung.mangossh"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "website.sung.mangossh"
        minSdk = (nativeConfig["androidApi"] as Number).toInt()
        ndk {
            abiFilters += nativeAbis
            debugSymbolLevel = "FULL"
        }
        externalNativeBuild.cmake.arguments += "-DANDROID_STL=c++_static"
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = nativeConfig["cmake"].toString()
        }
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("github") {
            dimension = "distribution"
        }
        create("fdroid") {
            dimension = "distribution"
        }
    }

    signingConfigs {
        create("release") {
            // Do not attach a partially populated signing configuration: Gradle
            // would otherwise read a path or password that is not safe to expose.
            if (hasReleaseSigning) {
                storeFile = file(requireNotNull(releaseStorePath))
                storePassword = requireNotNull(releaseStorePassword)
                keyAlias = requireNotNull(releaseKeyAlias)
                keyPassword = requireNotNull(releaseKeyPassword)
            }
        }
    }

    buildTypes {
        release {
            // GitHub Actions supplies the complete signing material only for the
            // signed release workflow. This preserves unsigned local builds.
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            optimization {
                enable = true
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }

    // Mosh is executed from nativeLibraryDir, so native assets must be copied
    // out of the APK rather than memory-mapped in place.
    packaging {
        jniLibs {
            useLegacyPackaging = true
            // These producers already own stripping; preserve their verified bytes.
            keepDebugSymbols += setOf("**/libmosh_client.so", "**/libgojni.so")
        }
    }

    // The in-app language setting switches locales at runtime, so an App Bundle
    // must keep every language instead of only those installed on the device.
    bundle {
        language {
            enableSplit = false
        }
    }

}


/** Writes the vendored Tailscale release as a Kotlin constant for display in Settings. */
abstract class GenerateEmbeddedTsnetBuildInfo : DefaultTask() {
    @get:Input
    abstract val tailscaleVersion: Property<String>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        val packageDir = outputDirectory.get().asFile
            .resolve("website/sung/mangossh/session/tsnet")
        packageDir.mkdirs()
        packageDir.resolve("EmbeddedTsnetBuildInfo.kt").writeText(
            """
            |// Generated by the :app build from native/tsnetbridge/go.mod.
            |// Do not edit.
            |package website.sung.mangossh.session.tsnet
            |
            |/** Tailscale release the embedded tsnet bridge in this build was compiled from. */
            |internal object EmbeddedTsnetBuildInfo {
            |    const val TAILSCALE_VERSION: String = "${tailscaleVersion.get()}"
            |}
            |
            """.trimMargin(),
        )
    }
}

val generateEmbeddedTsnetBuildInfo = tasks.register<GenerateEmbeddedTsnetBuildInfo>("generateEmbeddedTsnetBuildInfo") {
    group = "build"
    description = "Generates the vendored Tailscale version constant shown in Settings."
    tailscaleVersion.set(embeddedTailscaleVersion)
}

androidComponents.onVariants { variant ->
    val generateAppBuildInfo = tasks.register<GenerateAppBuildInfo>(
        "generate${variant.name.replaceFirstChar(Char::uppercaseChar)}AppBuildInfo",
    ) {
        group = "build"
        description = "Generates the source revision and distribution shown in About."
        gitRevision.set(appBuildRevision)
        distribution.set(variant.productFlavors.single { it.first == "distribution" }.second)
        outputDirectory.set(layout.buildDirectory.dir("generated/res/appBuildInfo/${variant.name}"))
    }
    requireNotNull(variant.sources.res) { "Android resources are required" }
        .addGeneratedSourceDirectory(generateAppBuildInfo, GenerateAppBuildInfo::getOutputDirectory)
    variant.sources.jniLibs?.addGeneratedSourceDirectory(buildMosh, MoshBuild::getJniDirectory)
    variant.sources.assets?.addGeneratedSourceDirectory(buildMosh, MoshBuild::getAssetsDirectory)
    tasks.matching { it.name == "pre${variant.name.replaceFirstChar(Char::uppercaseChar)}Build" }
        .configureEach { dependsOn(verifyNoNativeSourceBinaries) }
    if (variant.buildType == "release") {
        tasks.matching { it.name == "pre${variant.name.replaceFirstChar(Char::uppercaseChar)}Build" }
            .configureEach { dependsOn(verifyReleaseNativeInputs) }
    }
    requireNotNull(variant.sources.kotlin) { "Kotlin sources are required" }
        .addGeneratedSourceDirectory(
            generateEmbeddedTsnetBuildInfo,
            GenerateEmbeddedTsnetBuildInfo::outputDirectory,
        )
}

val releaseTag = providers.gradleProperty("releaseTag")
val localizedReleaseNotes = listOf(
    "en-US" to rootProject.file(
        "fastlane/metadata/android/en-US/changelogs/$appVersionCode.txt",
    ),
    "zh-CN" to rootProject.file(
        "fastlane/metadata/android/zh-CN/changelogs/$appVersionCode.txt",
    ),
)

tasks.register("verifyReleaseVersion") {
    group = "verification"
    description = "Verifies the app version, optional release tag, and localized release notes."

    val expectedVersionName = appVersionName
    val expectedVersionCode = appVersionCode
    val expectedNoteLocales = localizedReleaseNotes.map { it.first }
    val expectedNotePaths = localizedReleaseNotes.map { it.second.absolutePath }
    val expectedNoteDisplayPaths = localizedReleaseNotes.map {
        it.second.relativeTo(rootProject.projectDir).invariantSeparatorsPath
    }

    inputs.files(appVersionFile, appVersionCodeFile)
    inputs.files(localizedReleaseNotes.map { it.second })
    inputs.property("versionName", expectedVersionName)
    inputs.property("versionCode", expectedVersionCode)
    inputs.property("releaseTag", releaseTag.orElse(""))

    doLast {
        val suppliedTag = inputs.properties.getValue("releaseTag").toString()
        if (suppliedTag.isNotEmpty()) {
            require(suppliedTag == "v$expectedVersionName") {
                "Release tag '$suppliedTag' does not match version.txt; " +
                    "expected 'v$expectedVersionName'."
            }
        }

        expectedNotePaths.indices.forEach { index ->
            val notesPath = expectedNotePaths[index]
            val notesDisplayPath = expectedNoteDisplayPaths[index]
            val locale = expectedNoteLocales[index]
            val notesFile = File(notesPath)
            require(notesFile.isFile && notesFile.readText(Charsets.UTF_8).isNotBlank()) {
                "Missing non-empty $locale release notes for versionCode $expectedVersionCode: " +
                    notesDisplayPath
            }
        }

        logger.lifecycle(
            "MangoSSH release version verified: versionName={} versionCode={}",
            expectedVersionName,
            expectedVersionCode,
        )
    }
}

dependencies {
    compileOnly(project(":native:tsnetbridge-api"))
    runtimeOnly(files(embeddedTsnetAar).builtBy(buildEmbeddedTsnetAar))
    testCompileOnly(project(":native:tsnetbridge-api"))
    androidTestCompileOnly(project(":native:tsnetbridge-api"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(project(":third_party:cbssh"))
    runtimeOnly(libs.slf4j.nop)
    implementation(project(":third_party:termlib"))
    implementation(libs.androidx.biometric)

    implementation(libs.okhttp)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.junit)
    testImplementation(libs.json)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
