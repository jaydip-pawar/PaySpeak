import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.kapt")
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.isFile) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.pp.payspeak"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.pp.payspeak"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        val customApiUrl = (project.findProperty("PAYSPEAK_API_URL") as String?)?.trim()?.trimEnd('/')
        val defaultCloudflareUrl = "https://payspeak-api.payspeak-in.workers.dev"
        val apiUrl = customApiUrl ?: defaultCloudflareUrl
        buildConfigField("String", "API_BASE_URL", "\"$apiUrl\"")
        buildConfigField("String", "MODEL_CDN_BASE_URL", "\"$apiUrl/models\"")
        buildConfigField("String", "VIDEO_CDN_BASE_URL", "\"$apiUrl/videos\"")
        buildConfigField("String", "SUPPORT_EMAIL", "\"support@payspeak.in\"")
        buildConfigField("String", "SUPPORT_WHATSAPP", "\"+919999999999\"")
        buildConfigField("String", "PRIVACY_URL", "\"https://payspeak.in/privacy\"")
        buildConfigField("String", "TERMS_URL", "\"https://payspeak.in/terms\"")
        val admobAppId = (project.findProperty("PAYSPEAK_ADMOB_APP_ID") as String?)?.trim()
            ?: "ca-app-pub-3940256099942544~3347511713"
        val admobRewardedId = (project.findProperty("PAYSPEAK_ADMOB_REWARDED_ID") as String?)?.trim()
            ?: "ca-app-pub-3940256099942544/5224354917"
        val applovinSdkKey = (project.findProperty("PAYSPEAK_APPLOVIN_SDK_KEY") as String?)?.trim() ?: ""
        val applovinRewardedId = (project.findProperty("PAYSPEAK_APPLOVIN_REWARDED_ID") as String?)?.trim() ?: ""
        manifestPlaceholders["admobAppId"] = admobAppId
        buildConfigField("String", "ADMOB_REWARDED_UNIT_ID", "\"$admobRewardedId\"")
        buildConfigField("String", "APPLOVIN_SDK_KEY", "\"$applovinSdkKey\"")
        buildConfigField("String", "APPLOVIN_REWARDED_UNIT_ID", "\"$applovinRewardedId\"")
    }

    androidResources {
        localeFilters += listOf("en", "hi", "mr", "gu", "bn", "kn", "te")
    }

    buildFeatures {
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    signingConfigs {
        create("release") {
            val storePath = keystoreProps.getProperty("storeFile")
            if (!storePath.isNullOrBlank()) {
                storeFile = rootProject.file(storePath)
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
        }
        create("directApk") {
            dimension = "distribution"
            buildConfigField("String", "DISTRIBUTION_CHANNEL", "\"directApk\"")
        }
    }

    buildTypes {
        debug {
            val customApiUrl = (project.findProperty("PAYSPEAK_API_URL") as String?)?.trim()?.trimEnd('/')
            val debugApiUrl = customApiUrl ?: "https://payspeak-api.payspeak-in.workers.dev"
            buildConfigField("String", "API_BASE_URL", "\"$debugApiUrl\"")
            buildConfigField("String", "MODEL_CDN_BASE_URL", "\"$debugApiUrl/models\"")
            buildConfigField("String", "VIDEO_CDN_BASE_URL", "\"$debugApiUrl/videos\"")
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
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.onnxruntime.android)
    implementation(libs.billing.ktx)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.play.services.ads)
    implementation(libs.applovin.sdk)
    implementation(libs.applovin.google.adapter)
    implementation(libs.applovin.inmobi.adapter)
    "playStoreImplementation"(libs.play.app.update)
    "playStoreImplementation"(libs.play.app.update.ktx)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    kapt(libs.androidx.room.compiler)
}