plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.flatcam.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.filmtarget.filtarpro.next"
        minSdk = 29
        targetSdk = 34
        versionCode = 38
        versionName = "2.0.37"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}
