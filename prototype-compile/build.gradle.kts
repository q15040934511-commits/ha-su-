plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.xpanmode.prototypecompile"
    compileSdk = 36

    defaultConfig {
        minSdk = 29
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    sourceSets.named("main") {
        // The Android Kotlin plugin compiles Kotlin files from this source dir.
        // No app module exists and no APK is assembled by the CI task.
        java.srcDir("../prototype")
    }
}
