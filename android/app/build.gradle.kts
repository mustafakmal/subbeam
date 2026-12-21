plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val opensubtitlesAppKey = providers.gradleProperty("opensubtitlesAppKey").orElse("").get()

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
    kotlinOptions { jvmTarget = "1.8" }
}
