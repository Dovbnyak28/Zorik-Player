import com.android.build.api.variant.FilterConfiguration
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.detekt)
    alias(libs.plugins.androidx.baselineprofile)
    alias(libs.plugins.roborazzi)
}

/** Local opt-in fixture. The generator is not cacheable; shipping variants never register it. */
@org.gradle.work.DisableCachingByDefault(because = "The local playlist may contain private stream credentials")
abstract class GenerateTemporaryPlaylistAssets : DefaultTask() {
    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val playlistFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        val directory = outputDirectory.get().asFile
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create temporary fixture directory" }
        val target = directory.resolve("temporary-playlist.m3u8")
        val source = playlistFile.orNull?.asFile
        if (source == null) {
            // Removing the opt-in must also remove a fixture left by an earlier debug build.
            check(!target.exists() || target.delete()) { "Cannot remove previous temporary fixture" }
        } else {
            check(source.length() in 1..8_388_608) { "Temporary playlist must be between 1 byte and 8 MiB" }
            source.copyTo(target, overwrite = true)
        }
    }
}

val temporaryPlaylistAssets = tasks.register<GenerateTemporaryPlaylistAssets>("generateTemporaryPlaylistAssets") {
    val localPath = providers.gradleProperty("zorik.temporaryPlaylist")
    if (localPath.isPresent) playlistFile.set(layout.projectDirectory.file(localPath.get()))
    outputDirectory.set(layout.buildDirectory.dir("generated/temporaryPlaylistAssets/debug"))
}

/**
 * Whether this invocation is producing an Android App Bundle rather than APKs - see the `splits`
 * block, which has to switch itself off when it is.
 *
 * Read from the requested task names rather than from a property, so that the plain
 * `./gradlew bundleRelease` a release runbook (or Play's own tooling) would use just works, with
 * nothing extra to remember. It is deliberately broad: `bundleRelease`, `bundleDebug` and
 * `:app:bundleRelease` all match.
 */
val isBundleBuild: Boolean = gradle.startParameter.taskNames.any { it.contains("bundle", ignoreCase = true) }

detekt {
    // Default rule set plus a handful of Compose-awareness overrides (see the config file) - not
    // a hand-tuned ruleset. The baseline is empty and stays so (scripts/check-detekt-baseline.sh):
    // a finding is fixed or suppressed with a reason at the site. CI runs the plain `detekt` task
    // and the type-resolved ones, which detekt 2 needs for part of its rules: `detektDebug` for
    // production code, `detektDebugUnitTest` and `detektDebugAndroidTest` for every test source set.
    buildUponDefaultConfig = true
    config.setFrom("$rootDir/config/detekt/detekt.yml")
    baseline = file("$rootDir/config/detekt/baseline.xml")
}

android {
    namespace = "app.zorik.player"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.zorik.player"
        minSdk = 24
        targetSdk = 36
        // CI overrides these via -Pzorik.versionCode/-Pzorik.versionName; the defaults below
        // are what local (non-CI) builds get.
        versionCode = (project.findProperty("zorik.versionCode") as String?)?.toInt() ?: 17
        versionName = (project.findProperty("zorik.versionName") as String?) ?: "0.9.8"
        // Real Google Play checkout. Only a build installed from Play can be paid for, so only the
        // play variant turns it on; the GitHub APK and debug keep the honest "no store" provider.
        buildConfigField("boolean", "PLAY_BILLING_LIVE", "false")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            // 32-bit x86 is dropped outright rather than merely split off: no shipping Android
            // device uses it, and every current emulator image is x86_64. It was 6.2MB of the
            // native software decoders are built in :ffmpegdecoder for these shipping ABIs.
            // for an audience of nobody.
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86_64")
        }
    }

    // Package the reviewed legal documents in the APK as well as in the repository. The in-app
    // Privacy Policy screen reads this same HTML, so the copy shown to users cannot silently drift
    // away from the copy published for the store listing.
    sourceSets {
        getByName("main") {
            assets.srcDir(rootProject.file("legal"))
        }
        // Only original synthetic decoder media, never provider playlists or third-party content.
        getByName("androidTest") {
            assets.srcDir(rootProject.file("ffmpegdecoder/src/androidTest/assets"))
        }
    }

    // Native code is 78% of the release APK (22.6MB of 29.1MB), all of it the same FFmpeg decoders
    // built four times over. A per-ABI APK carries one of them: ~11.7MB for arm64-v8a against
    // 29.1MB before, i.e. what a phone actually downloads drops by well over half.
    //
    // universalApk stays on because this app is realistically sideloaded as often as it is
    // installed from a store, and a universal APK is the only one that can be handed to someone
    // without first asking what CPU their phone has. Publishing to Play Store would not need any
    // of this - `bundleRelease` produces an .aab and Play does the same split server-side - but
    // the bundle path cannot serve a direct download.
    //
    // The two outputs are alternatives, and AGP will not build them together: with per-ABI splits
    // configured, `bundleRelease` fails outright with "Multiple shrunk-resources files found ...
    // Please disable building multiple APKs when building an Android app bundle"
    // (issuetracker.google.com/402800800). Since Play does its own splitting from the bundle, the
    // block below simply turns itself off for a bundle build, leaving `assembleRelease` unchanged.
    splits {
        abi {
            isEnable = !isBundleBuild
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86_64")
            isUniversalApk = true
        }
    }

    signingConfigs {
        create("release") {
            // ZORIK_* since the rename (the signed-release workflow passes these); the pre-rename
            // UACAST_* names are still read for an existing local ~/.gradle/gradle.properties.
            // One prefix is used as a whole, so a half-migrated setup cannot pair one keystore's
            // file with another's password.
            fun lookup(key: String): String? =
                System.getenv(key)?.takeIf(String::isNotBlank) ?: (project.findProperty(key) as String?)?.takeIf(String::isNotBlank)
            val prefix = if (lookup("ZORIK_STORE_FILE") != null) "ZORIK_" else "UACAST_"
            fun credential(name: String): String? = lookup(prefix + name)
            val storeFilePath = credential("STORE_FILE")
            if (!storeFilePath.isNullOrBlank()) {
                storeFile = file(storeFilePath)
                storePassword = credential("STORE_PASSWORD")
                keyAlias = credential("KEY_ALIAS")
                keyPassword = credential("KEY_PASSWORD")
                // v2 alone is what AGP defaults to here, and it is enough to install. v3 is what
                // makes signing-key rotation possible at all on Android 9+ - without it the key
                // created for the first release is the only key this app can ever be updated with,
                // permanently. Adding it later works, but only from that release forward, so the
                // one moment it is free is before anything has shipped. v1 stays off: it is only
                // needed below API 24, and minSdk is 24.
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val releaseSigning = signingConfigs.getByName("release")
            if (releaseSigning.storeFile != null) {
                signingConfig = releaseSigning
            }
            val signingMissing = releaseSigning.storeFile?.isFile != true ||
                releaseSigning.storePassword.isNullOrBlank() ||
                releaseSigning.keyAlias.isNullOrBlank() ||
                releaseSigning.keyPassword.isNullOrBlank()
            if (
                (project.findProperty("zorik.requireSigning") as String?)?.toBoolean() == true &&
                    signingMissing
            ) {
                throw GradleException(
                    "Release signing is required but ZORIK_STORE_FILE/ZORIK_* credentials are missing",
                )
            }
        }
        create("play") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
            buildConfigField("boolean", "PLAY_BILLING_LIVE", "true")
        }
        debug {
            isMinifyEnabled = false
            applicationIdSuffix = ".debug"
        }
        // Local opt-in minified regression package: never replace the release/debug user's data.
        // Disabled in normal builds so it cannot silently add a distribution variant.
        if (providers.gradleProperty("zorik.minifiedRegression").orNull == "true") {
            create("minifiedRegression") {
                initWith(getByName("release"))
                matchingFallbacks += listOf("release")
                applicationIdSuffix = ".debug.minified"
                signingConfig = signingConfigs.getByName("debug")
                versionNameSuffix = "-minified-regression"
                testProguardFiles("minified-regression-test-rules.pro")
            }
        }
    }
    if (providers.gradleProperty("zorik.minifiedRegression").orNull == "true") {
        testBuildType = "minifiedRegression"
        // SDK-only probe avoids AndroidJUnitRunner's shared classpath assumptions after R8.
        defaultConfig.testInstrumentationRunner = "app.zorik.player.player.MinifiedNativeProbeRunner"
    }

    compileOptions {
        // minSdk is 24, but the app uses java.time (EPG day schedules, the guide sheet's clock
        // formatting, the backup filename's date) which the platform only ships from API 26. On
        // Android 7.0/7.1 those calls were a NoClassDefFoundError at runtime - a crash on opening
        // the EPG guide, not a warning. Desugaring backports them into the APK instead.
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            // These third-party binaries are pre-stripped (no .debug_* or .symtab sections),
            // but AGP still tries to invoke an NDK strip tool for them. Keeping only this explicit
            // list avoids a noisy no-op when the NDK is not installed and does not widen the rule
            // to future native dependencies that may actually contain debug symbols.
            keepDebugSymbols += listOf(
                "**/libandroidx.graphics.path.so",
                "**/libavcodec.so",
                "**/libavutil.so",
                "**/libswresample.so",
                "**/libswscale.so",
            )
        }
    }

    lint {
        // CI runs lintDebug and treats it as a gate (see .github/workflows/android-ci.yml), which
        // only means anything if a *new* finding fails the build rather than joining a growing pile.
        abortOnError = true

        // Warnings count too, now that there are none left. The 97 this project used to carry were
        // not harmless: a genuinely wrong @VisibleForTesting on a production API and eight dead
        // colors sat in that list for as long as it was long enough to stop reading. Every check
        // deliberately not being obeyed is named, with its reason, in app/lint.xml - so the honest
        // way to add a warning is to fix it or to argue for it there, not to let the count creep.
        warningsAsErrors = true
    }

    testOptions {
        unitTests {
            // Required by Robolectric/Roborazzi: the screenshot tests render real Compose UI, which
            // needs the merged resources and the AAPT-generated table, not stubs. Flipping this on
            // affects every unit test, so it landed in its own commit with the full suite re-run.
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }

}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// Every APK of one release shares a versionCode by default, which a store rejects outright when
// several per-ABI APKs are uploaded together (see the splits block above) - it has no way to tell
// which one to serve an upgrading device. Multiplying the base code by ten and adding a per-ABI
// digit keeps ordering intact within an ABI and, since the offsets ascend with how "capable" the
// ABI is, makes a 64-bit device prefer the 64-bit APK when it could install either.
//
// **The universal APK has to be the highest of the four, not the lowest.** It used to keep the
// plain base code, which put it below every per-ABI APK of the same release - and a versionCode
// that goes down is not an update, it is an install Android refuses outright ("App not installed").
// So anyone who took the arm64 APK of 0.9.0 (code 92) could never move to the universal APK of any
// release until the base itself passed 9.3, and could not be updated from Play either, since a
// bundle carries no ABI filter and would land on the same plain base code. Universal is the build
// that runs everywhere, so it is the one every other install must be able to move *to*; the
// direction it cannot go - universal to per-ABI - costs nothing, because there is no device the
// universal APK fails to serve.
private val abiVersionCodeOffsets = mapOf<String?, Int>(
    "armeabi-v7a" to 1,
    "arm64-v8a" to 2,
    "x86_64" to 3,
    // No ABI filter: the universal APK, and every artifact of a bundle build, where the splits
    // block turns itself off entirely.
    null to 4,
)

androidComponents {
    onVariants { variant ->
        if (variant.name == "debug") {
            variant.sources.assets?.addGeneratedSourceDirectory(
                temporaryPlaylistAssets,
                GenerateTemporaryPlaylistAssets::outputDirectory,
            )
        }
        // The Baseline Profile plugin creates these variants after the Android extension is
        // evaluated, so a conventional static source-set lookup cannot see them. Register through
        // the Variant API at the point they actually exist. The same registration also attaches
        // the manifest overlay; generated source sets do not discover it on their own.
        if (variant.name == "benchmarkRelease" || variant.name == "nonMinifiedRelease") {
            // Register through AGP's Java source API: Kotlin Android also compiles `.kt` files
            // from these directories, while its parallel Kotlin source-set API is deprecated.
            variant.sources.java?.addStaticSourceDirectory("src/benchmarkFixtures/kotlin")
            variant.sources.assets?.addStaticSourceDirectory("src/benchmarkFixtures/assets")
            variant.sources.manifests.addStaticManifestFile("src/${variant.name}/AndroidManifest.xml")
        }
        variant.outputs.forEach { output ->
            val abi = output.filters
                .find { it.filterType == FilterConfiguration.FilterType.ABI }
                ?.identifier
            val offset = abiVersionCodeOffsets[abi] ?: return@forEach
            val base = output.versionCode.orNull ?: return@forEach
            output.versionCode.set(base * 10 + offset)
        }
    }
}

// Generated by :baselineprofile's BaselineProfileGenerator into src/main/baseline-prof.txt,
// replacing the hand-authored stopgap described in the README's "Stack" section - see
// docs/RELEASING.md for how/when to regenerate. automaticGenerationDuringBuild stays off so this
// never runs as a side effect of an ordinary build; it's invoked explicitly.
baselineProfile {
    automaticGenerationDuringBuild = false
}

dependencies {
    implementation(project(":core"))
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.exoplayer.dash)
    implementation(libs.media3.ui)
    implementation(libs.media3.session)
    implementation(libs.media3.cast)
    implementation(libs.media3.datasource.okhttp)
    implementation(project(":ffmpegdecoder"))

    implementation(libs.play.services.cast.framework)

    implementation(libs.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.coil.svg)

    implementation(libs.kotlinx.coroutines.android)

    baselineProfile(project(":baselineprofile"))

    // LeakCanary used to sit here, debug-only. Removed after never reporting anything: the leak it
    // was brought in for - the double ExoPlayer - had already been found by hand, and what keeps
    // that particular one from coming back is PlayerViewModel's own `liveInstances` counter, which
    // fails loudly in every debug build and in the unit tests. The cost was paid on every debug run
    // in heap dumps and build time. If a leak is suspected again, this is one line to put back.

    implementation(libs.play.billing)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.org.json)

    // Instrumentation smoke test only - not run in CI (no emulator available there), but
    // :app:assembleDebugAndroidTest keeps it compiling. See MainActivitySmokeTest.
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.uiautomator)
    debugImplementation(libs.compose.ui.test.manifest)

    // Screenshot tests (see docs/SCREENSHOT_TESTING.md). compose-ui-test-junit4 is needed on the
    // unit-test classpath too, not just androidTest: Roborazzi drives the same createComposeRule.
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.compose.ui.test.manifest)
}

/**
 * Robolectric downloads the `android-all` runtime jar it executes against over its own HTTP client
 * at test time, and in this environment that fetch dies with an SSLHandshakeException ("unable to
 * find valid certification path") while Gradle resolves the very same artifact from the very same
 * host without complaint - so the problem is Robolectric's fetcher and its trust store, not
 * reachability. That single fact is what kept screenshot testing shelved; see
 * docs/SCREENSHOT_TESTING.md for the full diagnosis.
 *
 * The fix is to let Gradle do the fetching and put Robolectric in offline mode against the result.
 * No copy step is needed: Gradle's cache already stores the artifact alone in a per-hash directory
 * under exactly the `android-all-instrumented-<version>.jar` name Robolectric's offline resolver
 * looks for, so pointing `robolectric.dependency.dir` at that directory is enough - which also
 * avoids duplicating a 203MB jar into the build directory on every checkout.
 */
val robolectricSdk: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    robolectricSdk(libs.robolectric.android.all.instrumented)
}

/**
 * Compose-rule tests can only run against the debug variant, so release-like unit-test tasks skip
 * them.
 *
 * `createComposeRule()` launches `androidx.activity.ComponentActivity`, declared solely by the
 * `compose-ui-test-manifest` artifact - a `debugImplementation` dependency, since it exists to host
 * tests and has no business in a release build. Its manifest entry is merged into the debug manifest
 * only, so under `testReleaseUnitTest` or `testPlayUnitTest` these fail at rule setup with "Unable
 * to resolve activity for Intent ... androidx.activity.ComponentActivity", which says nothing
 * about variants and reads like a broken test. CI and the signed-release workflow run
 * `verifyRoborazziDebug` (the whole debug suite plus golden verification), so nothing goes
 * uncovered by excluding them from either release-like task.
 *
 * By category rather than class-name pattern so renaming or moving a test cannot quietly drop it
 * back into the release run - see [app.zorik.player.testing.RequiresComposeTestManifest].
 */
private val composeTestManifestCategory = "app.zorik.player.testing.RequiresComposeTestManifest"

tasks.withType<Test>().configureEach {
    // Matched by name inside this lazy block rather than tasks.named("testReleaseUnitTest"): AGP
    // registers the per-variant test tasks itself, and they do not exist yet while this file is
    // being evaluated.
    if (name == "testReleaseUnitTest" || name == "testPlayUnitTest") {
        useJUnit { excludeCategories(composeTestManifestCategory) }
    }
    // Resolved lazily through a provider so the 203MB artifact is only fetched when tests actually
    // run, and so the wiring survives the configuration cache.
    val sdkDirectory = robolectricSdk.elements.map { it.first().asFile.parentFile.absolutePath }
    jvmArgumentProviders.add(
        CommandLineArgumentProvider {
            listOf(
                "-Drobolectric.offline=true",
                "-Drobolectric.dependency.dir=${sdkDirectory.get()}",
                // Roborazzi renders real pixels rather than Robolectric's default no-op canvas;
                // without NATIVE graphics every golden image comes out blank.
                "-Drobolectric.graphicsMode=NATIVE",
            )
        }
    )
}
