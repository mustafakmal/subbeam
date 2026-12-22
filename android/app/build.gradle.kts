plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val opensubtitlesAppKey = providers.gradleProperty("opensubtitlesAppKey").orElse("").get()
val releaseStorePath = providers.environmentVariable("ANDROID_KEYSTORE_PATH").orNull
val releaseStorePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").orNull
val releaseKeyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").orNull
val releaseKeyPassword = providers.environmentVariable("ANDROID_KEY_PASSWORD").orNull
val releaseSigningConfigured = listOf(releaseStorePath, releaseStorePassword, releaseKeyAlias, releaseKeyPassword)
    .all { !it.isNullOrBlank() }

android {
    namespace = "tv.subtitleoverlay"
    compileSdk = 36
    buildFeatures { buildConfig = true }
    defaultConfig {
        applicationId = "tv.subtitleoverlay"
        minSdk = 26
        targetSdk = 36
        versionCode = 49
        versionName = "1.39.0"
        buildConfigField("String", "OPENSUBTITLES_API_KEY", "\"$opensubtitlesAppKey\"")
    }
    signingConfigs {
        if (releaseSigningConfigured) {
            create("release") {
                storeFile = file(releaseStorePath!!)
                storePassword = releaseStorePassword!!
                keyAlias = releaseKeyAlias!!
                keyPassword = releaseKeyPassword!!
            }
        }
    }
    buildTypes {
        getByName("release") {
            if (releaseSigningConfigured) signingConfig = signingConfigs.getByName("release")
        }
    }
    kotlinOptions { jvmTarget = "1.8" }
}
