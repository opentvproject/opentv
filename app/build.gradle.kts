plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "app.opentv"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.opentv"
        minSdk = 23
        targetSdk = 36
        versionCode = 51
        versionName = "0.17.2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // What this app is known by at Trakt and at OpenSubtitles: -PTRAKT_CLIENT_ID=… or an
        // environment variable of the same name. Every copy of the app carries them, but they
        // belong to whoever registered the app there, so they aren't in the source. Without one,
        // there is no sign of that service in the app.
        for (name in listOf("TRAKT_CLIENT_ID", "OPENSUBTITLES_API_KEY")) {
            val value = listOf(providers.gradleProperty(name), providers.environmentVariable(name))
                .firstNotNullOfOrNull { it.orNull?.trim()?.ifEmpty { null } }.orEmpty()
            buildConfigField("String", name, "\"$value\"")
        }
    }

    /*
     * Two builds of the same app. "github" is the one published on GitHub releases: it checks
     * GitHub for updates and installs them itself. "play" is the Google Play build: Play does its
     * own updating and forbids an app installing APKs, and several permissions are restricted to
     * other kinds of app, so this build leaves those out (see src/play/AndroidManifest.xml).
     */
    flavorDimensions += "store"
    productFlavors {
        create("github") {
            dimension = "store"
            isDefault = true
            buildConfigField("boolean", "PLAY_STORE", "false")
        }
        create("play") {
            dimension = "store"
            buildConfigField("boolean", "PLAY_STORE", "true")
        }
    }

    signingConfigs {
        create("upload") {
            // Populated from environment variables in CI. Absent locally, which is why the
            // release build type falls back to the debug key below.
            val storePath = providers.environmentVariable("KEYSTORE_PATH").orNull
            if (storePath != null) {
                storeFile = file(storePath)
                storePassword = providers.environmentVariable("KEYSTORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("KEY_ALIAS").orNull
                keyPassword = providers.environmentVariable("KEY_PASSWORD").orNull
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )

            /*
             * Falls back to the debug key when no keystore is configured.
             *
             * An *unsigned* APK cannot be installed on Android at all — it is rejected before
             * the user sees anything, with an error that explains nothing. For an early
             * project that means every tester is blocked on the maintainer setting up signing
             * infrastructure first.
             *
             * The trade-off is real and is written up in docs/RELEASING.md: moving to a
             * proper keystore later changes the signature, and Android will refuse to upgrade
             * over a debug-signed install. Set up real signing before announcing publicly.
             */
            signingConfig =
                if (providers.environmentVariable("KEYSTORE_PATH").orNull != null) {
                    signingConfigs.getByName("upload")
                } else {
                    signingConfigs.getByName("debug")
                }
        }
        debug {
            applicationIdSuffix = ".debug"
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            // 1.2 MB of tables for ciphers that nothing here uses: of BouncyCastle, the app only takes
            // the arithmetic of one curve.
            excludes += "/org/bouncycastle/pqc/**"
        }
        jniLibs {
            // Compress native libraries in the APK. The FFmpeg audio decoder is ~1.6 MB per ABI;
            // stored, it would add 6.6 MB to the download, compressed about half that. Android
            // unpacks only the device's own ABI on install.
            useLegacyPackaging = true
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
            // Gradle gives them 512 MB, and all of them run in one process. Robolectric keeps something of every
            // screen that was ever opened there. After 2,000 tests next to nothing was left, and the last ones
            // took five times as long as they need. Those that wait for something on the screen ran out of time.
            all { it.maxHeapSize = "2g" }
        }
    }

    sourceSets {
        getByName("main") {
            // FFmpeg's audio decoders, for sound formats a box has no decoder of its own for
            // (Dolby Digital, DTS, TrueHD...; issue #125). Media3's FFmpeg glue plus prebuilt
            // native libraries; ffmpeg-audio/build-natives.sh rebuilds those from source.
            java.srcDir("$rootDir/ffmpeg-audio/java")
            jniLibs.srcDir("$rootDir/ffmpeg-audio/jniLibs")
        }
        getByName("debug") {
            // The exported Room schemas, so the migration tests can read the same files
            // the instrumented ones do. Without this, a migration that does not produce
            // exactly the schema Room expects is only found on a user's device.
            //
            // The debug variant only: the release APK has no reason to carry 460 KB of
            // schema history, and the unit tests run against debug.
            assets.srcDir("$projectDir/schemas")
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.navigation.compose)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.exoplayer.dash)
    implementation(libs.media3.exoplayer.rtsp)
    implementation(libs.media3.ui)
    implementation(libs.media3.session)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.muxer)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.work.runtime)
    // Storage Access Framework helpers - write recordings to a plugged-in USB / external
    // drive via a user-granted tree URI, with no storage permission.
    implementation(libs.androidx.documentfile)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.zxing.core)
    // .xz XMLTV guides (gzip and zip come with the platform).
    implementation(libs.xz)
    // Annotations only, for the bundled Media3 FFmpeg decoder source (ffmpeg-audio/java).
    compileOnly(libs.checker.qual)

    // SMB/CIFS client for recording to a NAS (Synology etc.) and playing those recordings
    // back in-app over the network. Pure-Java SMB2/3, no native bits.
    implementation(libs.smbj)
    // smbj has it with it. Used directly for the arithmetic of the P-256 curve (CodeAgreement).
    implementation(libs.bouncycastle)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.room.testing)
    testImplementation(libs.androidx.test.ext.junit)
}
