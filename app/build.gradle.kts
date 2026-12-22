plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.xpanmode.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.xpanmode.hasslekam"
        minSdk = 29
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0-glass"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets.named("main") {
        // The application directly compiles the shared Camera2 prototype sources.
        java.srcDir("../prototype")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
