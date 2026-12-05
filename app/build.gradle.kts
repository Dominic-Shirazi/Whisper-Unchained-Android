// This file defines build configuration and dependencies for the Whisper Remote Android application module (:app).
// It configures compileSdk, minSdk, signingConfigs, build features (BuildConfig generation), and dependencies.

// Reason for edit: Bump versionCode to 12 for live practice mic recording, QR scan auto-advance, battery intent, and IME style sheet fix
// Reason for edit: Bump versionCode to 11 for OkHttp main looper dispatch & FGS mic permission crash fix per F-26
// Reason for edit: Bump versionCode to 10 for Page 3 mic glyph size fix per F-25
// Reason for edit: Bumped versionCode = 8, versionName = "1.2.0" and configured Jetpack Compose for v1.2 makeover per F-20, F-21.
// Reason for edit: Added dist flavor dimension (play and full flavors) with versionCode = 7, versionName = "1.1.0" per contract F-18.
// Reason for edit: Bumped versionCode = 6, versionName = "1.0.3" for Done button and outside tap consumption (F-17).
// Reason for edit: Bumped versionCode = 5, versionName = "1.0.2" for first-run checklist (F-16) and smart cleanup default (K-10).
// Reason for edit: Bumped versionCode = 4, versionName = "1.0.1" for release deployment per contract F-15.
// Reason for edit: Set applicationId = com.cyrus_studio.whisperunchained (reflecting cyrus-studio.com domain) per contract F-14.
// Reason for edit: Set applicationId = com.cyrusstudio.whisperunchained, versionCode = 3, versionName = "1.0.0" per contract F-13.
// Reason for edit: Enabled buildFeatures.buildConfig to expose BuildConfig.DEBUG for privacy log gating per contract F-9.

import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

val localProperties = Properties().apply {
    val localPropertiesFile = rootProject.file("local.properties")
    if (localPropertiesFile.exists()) {
        load(FileInputStream(localPropertiesFile))
    }
}

val releaseStoreFile = localProperties.getProperty("RELEASE_STORE_FILE") ?: System.getenv("RELEASE_STORE_FILE")
val releaseStorePassword = localProperties.getProperty("RELEASE_STORE_PASSWORD") ?: System.getenv("RELEASE_STORE_PASSWORD")
val releaseKeyAlias = localProperties.getProperty("RELEASE_KEY_ALIAS") ?: System.getenv("RELEASE_KEY_ALIAS")
val releaseKeyPassword = localProperties.getProperty("RELEASE_KEY_PASSWORD") ?: System.getenv("RELEASE_KEY_PASSWORD")

// Reason for edit: Include all ABIs in Play App Bundle (bundlePlayRelease) and debug emulator builds while keeping GitHub release APKs (assemble*Release) arm64-v8a only per F-70
val isReleaseApkTask = gradle.startParameter.taskNames.any {
    it.contains("assemble", ignoreCase = true) && it.contains("Release", ignoreCase = true)
}

android {
    namespace = "com.example.whisperremote"
    compileSdk = 36

    defaultConfig {
        // Reason for edit: Bump versionCode to 45 for F-83 ("Hey Whisper" default catchphrase across phone defaults, UI, and local AI commands)
        // Reason for edit: Switch to neutral Play applicationId com.cyrus_studio.dictation (and .full suffix) and bump versionCode to 44 per F-82
        applicationId = "com.cyrus_studio.dictation"
        // Reason for edit: Bump versionCode to 43 for F-80 auto-sync of cached PC skills in MainActivity ON_DEVICE mode
        // Reason for edit: Bump versionCode to 42 for F-80 (paired PC + An AI service runs cached PC skills on-device and persists PC skills across restarts)
        // Reason for edit: Bump versionCode to 41 for F-79 (phone-local skills with no PC, acronym catchphrase matching, first-pair PC copy prompt) and R-F78 UI polish (retail-first Advanced row, "Your PC", dynamic on-device heading)
        // Reason for edit: Bump versionCode to 40 for F-78 (3-way "Fix the text with" choice under On this phone: Nothing / Your PC / An AI service, standalone cloud/custom AI cleanup & edit commands, 1-tap key reuse)
        // Reason for edit: Bump versionCode to 39 for floating button freeze/ANR fix (bounded Accessibility tree walks, coalesced selection updates, single-IPC updateTypePillVisibility, and safe drag bounds)
        // Reason for edit: Bump versionCode to 38 for non-moving edge-docked floating button (TOP|END / TOP|START + reserved topLabel slot)
        // Reason for edit: Bump versionCode to 37 for collapsed Skill Library list with search, dynamic category filters, model filter, and TalkBack labels per F-76
        // Reason for edit: Bump versionCode to 36 for inline skill picker crash fix, IME-inset Edit box positioning, smooth drag/accessibility throttling, and Full-flavor restricted settings guidance per F-75
        // Reason for edit: Bump versionCode to 35 for idle highlight pill rename ("✎ N words") per F-74
        // Reason for edit: Bump versionCode to 34 for remembered highlight across Type pill & mic tap and blinking cursor in typed instruction box per F-73
        // Reason for edit: Bump versionCode to 33 for Adaptive Tier 3 foldable state preservation and split-screen fixes per F-71 & F-72
        // Reason for edit: Lower minSdk from 34 to 31 (Android 12+) and bump versionCode to 32 per F-70
        minSdk = 31
        targetSdk = 36
        // Reason for edit: Build 46: catchphrases for asking the AI can be changed on a phone with no PC
        versionCode = 46
        versionName = "1.3.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    flavorDimensions += "dist"
    productFlavors {
        create("play") {
            dimension = "dist"
            buildConfigField("boolean", "FEATURE_INTERNAL_AUDIO", "false")
            // Reason for edit: Play AAB and debug builds carry all ABIs (armeabi-v7a, arm64-v8a, x86, x86_64); GitHub play release APK stays arm64-v8a only per F-70
            if (isReleaseApkTask) {
                ndk {
                    abiFilters += listOf("arm64-v8a")
                }
            }
        }
        create("full") {
            dimension = "dist"
            applicationIdSuffix = ".full"
            buildConfigField("boolean", "FEATURE_INTERNAL_AUDIO", "true")
            // Reason for edit: Keep GitHub full APK trimmed to arm64-v8a only per F-30 & F-70
            ndk {
                abiFilters += listOf("arm64-v8a")
            }
        }
    }

    signingConfigs {
        if (!releaseStoreFile.isNullOrBlank() && file(releaseStoreFile).exists()) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    // Reason for edit: Expose BuildConfig.DEBUG for release log gating per contract F-9
    buildFeatures {
        buildConfig = true
        compose = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // Reason for edit: Enable android resources for Robolectric screenshot tests
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.okhttp)
    // Updated to match new dependency: Google Play Services Code Scanner for camera QR code pairing
    implementation(libs.play.services.code.scanner)
    // Updated to match new dependency: AndroidX Security Crypto for hardware-backed EncryptedSharedPreferences
    implementation(libs.androidx.security.crypto)

    // Jetpack Compose & Material 3 (v1.2 UI Makeover per F-20, F-21)
    val composeBom = platform(libs.compose.bom)
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.activity.compose)
    implementation(libs.navigation.compose)
    implementation(libs.lifecycle.viewmodel.compose)

    // Reason for edit: Add sherpa-onnx AAR for on-device transcription per contract 05 §2.1
    implementation(files("libs/sherpa-onnx-2.0.1.aar"))

    testImplementation(libs.junit)
    // Updated to match new dependency: org.json for JVM unit testing of JSON parsing
    testImplementation("org.json:json:20240303")
    // Reason for edit: Add MockWebServer and okhttp-tls for HTTPS & resumable download unit testing per F-29 & contract 06
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    testImplementation(libs.roborazzi.core)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    // Reason for edit: Upgrade ASM to 9.9 for Java 25 compatibility in Robolectric tests
    testImplementation("org.ow2.asm:asm:9.9")
    testImplementation("org.ow2.asm:asm-commons:9.9")
    testImplementation("org.ow2.asm:asm-util:9.9")
    testImplementation("org.ow2.asm:asm-analysis:9.9")
    testImplementation("org.ow2.asm:asm-tree:9.9")
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}