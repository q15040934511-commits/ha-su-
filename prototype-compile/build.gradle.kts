plugins {
    id("com.android.library")
}

android {
    namespace = "com.xpanmode.prototypecompile"
    compileSdk = 37

    defaultConfig {
        minSdk = 29
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets.named("main") {
        // Compile the independent Kotlin prototypes directly from the repo.
        // No application module or APK task is part of this harness.
        kotlin.directories += "../prototype"
    }
}
