plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 本机调试签名（keystore/ 不进仓库）。CI 上没有这个文件，就退回 AGP 自动生成的 debug key。
val localDebugKeystore = rootProject.file("keystore/debug.keystore")

android {
    namespace = "dev.recko.foldtouchpad"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "dev.recko.foldtouchpad"
        minSdk = 31
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-p0"
    }

    buildFeatures {
        aidl = true
        buildConfig = true
    }

    signingConfigs {
        if (localDebugKeystore.exists()) {
            create("p0debug") {
                storeFile = localDebugKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        debug {
            if (localDebugKeystore.exists()) {
                signingConfig = signingConfigs.getByName("p0debug")
            }
        }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
