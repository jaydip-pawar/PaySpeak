import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.kapt")
}

val keystorePropsFile = listOf(
    rootProject.file("private/keystore.properties"),
    rootProject.file("keystore.properties")
).firstOrNull { it.isFile } ?: rootProject.file("private/keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.isFile) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}
fun resolveKeystoreFile(rawPath: String?): File? {
    val cleaned = rawPath?.trim().orEmpty()
    if (cleaned.isEmpty()) return null
    val fromRoot = rootProject.file(cleaned)
    if (fromRoot.isFile) return fromRoot
    val relativeToProps = File(keystorePropsFile.parentFile, cleaned)
    return if (relativeToProps.isFile) relativeToProps else fromRoot
}

android {
    namespace = "com.pp.payspeak"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    defaultConfig {
        applicationId = "com.pp.payspeak"
        minSdk = 26
        targetSdk = 36
        versionCode = 7
        versionName = "1.0.6"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=none", "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
            }
        }
        val customApiUrl = (project.findProperty("PAYSPEAK_API_URL") as String?)?.trim()?.trimEnd('/')
        val defaultCloudflareUrl = "https://payspeak-api.payspeak-in.workers.dev"
        val apiUrl = customApiUrl ?: defaultCloudflareUrl
        buildConfigField("String", "API_BASE_URL", "\"$apiUrl\"")
        buildConfigField("String", "MODEL_CDN_BASE_URL", "\"$apiUrl/models\"")
        buildConfigField("String", "VIDEO_CDN_BASE_URL", "\"$apiUrl/videos\"")
        val supportEmail = (project.findProperty("PAYSPEAK_SUPPORT_EMAIL") as String?)?.trim()
            ?.takeIf { it.isNotEmpty() } ?: "support@payspeak.in"
        val supportWhatsApp = (project.findProperty("PAYSPEAK_SUPPORT_WHATSAPP") as String?)?.trim() ?: ""
        buildConfigField("String", "SUPPORT_EMAIL", "\"$supportEmail\"")
        buildConfigField("String", "SUPPORT_WHATSAPP", "\"$supportWhatsApp\"")
        buildConfigField("String", "PRIVACY_URL", "\"https://payspeak.in/privacy\"")
        buildConfigField("String", "TERMS_URL", "\"https://payspeak.in/terms\"")
        val admobAppId = (project.findProperty("PAYSPEAK_ADMOB_APP_ID") as String?)?.trim()
            ?.takeIf { it.isNotEmpty() } ?: "ca-app-pub-3940256099942544~3347511713"
        val admobRewardedId = (project.findProperty("PAYSPEAK_ADMOB_REWARDED_ID") as String?)?.trim()
            ?.takeIf { it.isNotEmpty() } ?: "ca-app-pub-3940256099942544/5224354917"
        manifestPlaceholders["admobAppId"] = admobAppId
        buildConfigField("String", "ADMOB_REWARDED_UNIT_ID", "\"$admobRewardedId\"")
    }

    androidResources {
        localeFilters += listOf("en", "hi", "mr", "gu", "bn", "kn", "te")
        noCompress += "psvp"
    }

    bundle {
        language {
            // Keep all 7 tiny UI strings.xml (~120 KB total) inside the base APK on Google Play
            // so PaySpeak's in-app language switcher works instantaneously & offline on any phone.
            enableSplit = false
        }
    }

    buildFeatures {
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    signingConfigs {
        create("release") {
            val resolvedStore = resolveKeystoreFile(keystoreProps.getProperty("storeFile"))
            if (resolvedStore != null) {
                storeFile = resolvedStore
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("playStore") {
            dimension = "distribution"
            isDefault = true
            buildConfigField("String", "DISTRIBUTION_CHANNEL", "\"playStore\"")
            buildConfigField("boolean", "IS_PLAY_STORE_FLAVOR", "true")
        }
        create("directApk") {
            dimension = "distribution"
            buildConfigField("String", "DISTRIBUTION_CHANNEL", "\"directApk\"")
            buildConfigField("boolean", "IS_PLAY_STORE_FLAVOR", "false")
        }
    }

    buildTypes {
        debug {
            val customApiUrl = (project.findProperty("PAYSPEAK_API_URL") as String?)?.trim()?.trimEnd('/')
            val debugApiUrl = customApiUrl ?: "https://payspeak-api.payspeak-in.workers.dev"
            buildConfigField("String", "API_BASE_URL", "\"$debugApiUrl\"")
            buildConfigField("String", "MODEL_CDN_BASE_URL", "\"$debugApiUrl/models\"")
            buildConfigField("String", "VIDEO_CDN_BASE_URL", "\"$debugApiUrl/videos\"")
            // Always force Google's official test ad IDs on debug builds so local testing never triggers an AdMob Invalid Traffic ban
            manifestPlaceholders["admobAppId"] = "ca-app-pub-3940256099942544~3347511713"
            buildConfigField("String", "ADMOB_REWARDED_UNIT_ID", "\"ca-app-pub-3940256099942544/5224354917\"")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (!keystoreProps.getProperty("storeFile").isNullOrBlank()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    // Add kapt arguments for Room schema generation
    kapt {
        arguments {
            arg("room.schemaLocation", "$projectDir/schemas")
            arg("room.incremental", "true")
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.viewpager2)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.dynamicanimation)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.onnxruntime.android)
    implementation(libs.billing.ktx)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.play.services.ads)
    implementation(libs.admob.inmobi.adapter)
    "playStoreImplementation"(libs.play.app.update)
    "playStoreImplementation"(libs.play.app.update.ktx)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    kapt(libs.androidx.room.compiler)
}

// Release safety guard: prevent accidentally uploading a Play Store release signed with debug
// credentials or wired to Google's test AdMob IDs. Pass -PPAYSPEAK_ALLOW_TEST_RELEASE=true only
// for local QA R8 smoke tests.
tasks.register("verifyPlayStoreReleaseConfig") {
    doLast {
        val allowTestRelease = (project.findProperty("PAYSPEAK_ALLOW_TEST_RELEASE") as String?)
            ?.equals("true", ignoreCase = true) == true
        if (allowTestRelease) {
            logger.warn("PAYSPEAK_ALLOW_TEST_RELEASE=true set — skipping production release signing/ad-key check (local QA only).")
            return@doLast
        }
        val errors = mutableListOf<String>()
        val resolvedStore = resolveKeystoreFile(keystoreProps.getProperty("storeFile"))
        if (resolvedStore == null || !resolvedStore.isFile) {
            errors += "Missing release upload keystore (private/keystore.properties -> storeFile)."
        }
        val admobApp = (project.findProperty("PAYSPEAK_ADMOB_APP_ID") as String?)?.trim().orEmpty()
        val admobRewarded = (project.findProperty("PAYSPEAK_ADMOB_REWARDED_ID") as String?)?.trim().orEmpty()
        if (admobApp.isEmpty() || admobApp.contains("3940256099942544")) {
            errors += "PAYSPEAK_ADMOB_APP_ID is missing or still using Google's test App ID."
        }
        if (admobRewarded.isEmpty() || admobRewarded.contains("3940256099942544")) {
            errors += "PAYSPEAK_ADMOB_REWARDED_ID is missing or still using Google's test Ad Unit ID."
        }
        if (errors.isNotEmpty()) {
            throw GradleException(
                "Blocked Play Store release build due to missing production config:\n - " +
                    errors.joinToString("\n - ") +
                    "\nConfigure keystore.properties & gradle.properties (or pass -PPAYSPEAK_ALLOW_TEST_RELEASE=true for local R8 QA)."
            )
        }
    }
}

tasks.configureEach {
    if (name == "bundlePlayStoreRelease" || name == "assemblePlayStoreRelease") {
        dependsOn("verifyPlayStoreReleaseConfig")
    }
}