plugins {
    id("com.android.application") version "8.11.1"
    id("org.jetbrains.kotlin.android") version "2.1.20"
}
val build = (System.getenv("VERSION_CODE") ?: "1").toInt()
android {
    namespace = "dev.mt.term"
    compileSdk = 36
    defaultConfig { applicationId = "dev.mt.term"; minSdk = 30; versionCode = build; versionName = "0.1.$build" }
    flavorDimensions += "dist"
    productFlavors {
        create("play") { dimension = "dist"; targetSdk = 36 }
        create("direct") { dimension = "dist"; targetSdk = 28; applicationIdSuffix = ".direct" }
    }
    lint { disable += "ExpiredTargetSdkVersion" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
