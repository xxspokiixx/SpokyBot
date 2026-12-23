plugins {
    id("com.android.application")
}

android {
    namespace = "com.openmausbot.test"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.openmausbot.test"
        applicationIdSuffix = (project.findProperty("appIdSuffix") as String?) ?: ""
        minSdk = 26
        // targetSdk 28 on purpose: 29+ domains deny execve() of files in the app's
        // own data directory, which the proot'ed Linux environment (binaries inside
        // files/linux) needs — the Termux precedent. Test-only, never store-distributed.
        targetSdk = 28
        versionCode = 7683000
        versionName = "0.7683.0"
    }

    // One key for every build, so a release can replace the previous install. CI's generated debug
    // key differs from a local one and Android then refuses the update as a package conflict.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    packaging {
        jniLibs {
            // libnodeexec.so is an ELF executable the service spawn()s, not a
            // dlopen target: modern Android keeps unextracted libs inside the
            // APK when useLegacyPackaging=false, and nativeLibraryDir would
            // then not contain the file.
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.conscrypt:conscrypt-android:2.5.3")
}
