import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 统一签名：本地读 keystore/keystore.properties（keytool 生成，不进仓库），
// CI 由 workflow 从 GitHub Secrets 还原同一份 key + properties。
// 这样本地 adb 装的包和 CI 产出的包签名一致，覆盖安装与「App 内更新」才成立。
val signingPropsFile = rootProject.file("keystore/keystore.properties")
val releaseKeyStore = rootProject.file("keystore/foldtouchpad.jks")
val signingProps = Properties()
if (signingPropsFile.exists()) signingPropsFile.inputStream().use { signingProps.load(it) }
val hasSigning = releaseKeyStore.exists() && signingProps.getProperty("storePassword") != null

android {
    namespace = "dev.recko.foldtouchpad"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "dev.recko.foldtouchpad"
        minSdk = 31
        targetSdk = 36
        versionCode = 4
        versionName = "0.4.0-p2.1"
    }

    buildFeatures {
        aidl = true
        buildConfig = true
    }

    signingConfigs {
        if (hasSigning) {
            create("app") {
                storeFile = releaseKeyStore
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            if (hasSigning) signingConfig = signingConfigs.getByName("app")
        }
        release {
            isMinifyEnabled = false
            if (hasSigning) signingConfig = signingConfigs.getByName("app")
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
