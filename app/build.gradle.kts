plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "uk.co.t60explorer"
    compileSdk = 35
    defaultConfig {
        applicationId = "uk.co.t60explorer"
        minSdk = 23
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
    }
}
