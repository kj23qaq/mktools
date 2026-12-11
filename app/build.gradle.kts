import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.mktools"
    compileSdk = 35

    buildFeatures {
        buildConfig = true
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
            isUniversalApk = false
        }
    }

    defaultConfig {
        applicationId = "com.mktools"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "WEBGL1_TEST", "false")
        }
        release {
            buildConfigField("boolean", "WEBGL1_TEST", "false")
        }
        create("webgl1") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".webgl1"
            versionNameSuffix = "-webgl1"
            matchingFallbacks += listOf("debug")
            buildConfigField("boolean", "WEBGL1_TEST", "true")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("org.mozilla.geckoview:geckoview:140.0.20250707120347")
}
