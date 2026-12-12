import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val releaseSigningPropertiesFile = rootProject.file("signing/release-signing.properties")
val releaseSigningProperties = Properties().apply {
    if (releaseSigningPropertiesFile.isFile) {
        releaseSigningPropertiesFile.inputStream().use(::load)
    }
}

val verifyReleaseSigning = tasks.register("verifyReleaseSigning") {
    doLast {
        check(releaseSigningPropertiesFile.isFile) {
            "Missing signing/release-signing.properties; release APKs must be signed."
        }
        val requiredProperties = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
        val missingProperties = requiredProperties.filter {
            releaseSigningProperties.getProperty(it).isNullOrBlank()
        }
        check(missingProperties.isEmpty()) {
            "Missing release signing properties: ${missingProperties.joinToString()}"
        }
        val keystore = rootProject.file(releaseSigningProperties.getProperty("storeFile"))
        check(keystore.isFile) {
            "Release keystore does not exist: ${keystore.path}"
        }
    }
}

tasks.configureEach {
    if (name == "validateSigningRelease") {
        dependsOn(verifyReleaseSigning)
    }
}

android {
    namespace = "com.mktools"
    compileSdk = 37
    compileSdkMinor = 2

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
        versionCode = 2
        versionName = "0.2.0"
    }

    signingConfigs {
        create("release") {
            storeFile = releaseSigningProperties.getProperty("storeFile")
                ?.let(rootProject::file)
            storePassword = releaseSigningProperties.getProperty("storePassword")
            keyAlias = releaseSigningProperties.getProperty("keyAlias")
            keyPassword = releaseSigningProperties.getProperty("keyPassword")
            storeType = releaseSigningProperties.getProperty("storeType")
        }
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "WEBGL1_TEST", "false")
        }
        release {
            signingConfig = signingConfigs.getByName("release")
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
    implementation("org.mozilla.geckoview:geckoview:162.0.20261204170453")
}
