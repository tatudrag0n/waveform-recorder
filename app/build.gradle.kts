import java.util.Properties

plugins {
    id("com.android.application")
}

/*
 * Signing is optional so anyone can build this project from a fresh clone:
 *
 * - If signing/keystore.properties exists (and points at an existing
 *   keystore), both debug and release builds are signed with that key.
 *   The maintainer uses this so the signer never changes between builds
 *   and overwrite installs keep working.
 * - If it does not exist, debug builds fall back to the standard Android
 *   debug key and release builds are produced unsigned.
 *
 * signing/keystore.properties and the keystore itself are gitignored and
 * must never be committed. The maintainer's build.sh refuses to build
 * without them and verifies the signer fingerprint after building.
 */
val signingDir = rootProject.file("signing")
val signingFile = signingDir.resolve("keystore.properties")
val signingProps: Properties? = if (signingFile.isFile) {
    Properties().apply { signingFile.inputStream().use { load(it) } }
} else {
    null
}
val signingStore = signingProps?.getProperty("storeFile")?.let { signingDir.resolve(it) }
val hasSigning = signingProps != null && signingStore != null && signingStore.isFile

android {
    namespace = "com.mct.waverec"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.mct.waverec"
        minSdk = 26
        targetSdk = 35
        versionCode = 28
        versionName = "2.15.1"

        // 文字起こし用 whisper.cpp（CPUのみ）。モデルは同梱しない。
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
        externalNativeBuild {
            cmake {
                cppFlags += "-O3"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    if (hasSigning) {
        signingConfigs {
            maybeCreate("debug").apply {
                storeFile = signingStore
                storePassword = signingProps!!.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
                enableV3Signing = true
            }
            create("release") {
                storeFile = signingStore
                storePassword = signingProps!!.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            if (hasSigning) {
                signingConfig = signingConfigs.getByName("debug")
            }
        }
        release {
            if (hasSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
