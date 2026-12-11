plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "top.qqq1942.sillytavern"
    compileSdk = 35

    defaultConfig {
        applicationId = "top.qqq1942.sillytavern"
        minSdk = 24
        targetSdk = 35
        versionCode = 2
        versionName = "1.1.0"

        val defaultUrl = (project.findProperty("ST_DEFAULT_URL") as String?)
            ?.takeIf { it.isNotBlank() }
            ?: "http://127.0.0.1:8000/"
        buildConfigField("String", "DEFAULT_SERVER_URL", "\"$defaultUrl\"")
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        create("release") {
            val keystoreFile = rootProject.file("keystore/sillytavern-release.jks")
            val storePwd = (project.findProperty("RELEASE_STORE_PASSWORD") as String?)
                ?: System.getenv("RELEASE_STORE_PASSWORD")
            val keyAliasVal = (project.findProperty("RELEASE_KEY_ALIAS") as String?)
                ?: System.getenv("RELEASE_KEY_ALIAS")
            val keyPwd = (project.findProperty("RELEASE_KEY_PASSWORD") as String?)
                ?: System.getenv("RELEASE_KEY_PASSWORD")
            if (keystoreFile.exists() && !storePwd.isNullOrBlank() && !keyAliasVal.isNullOrBlank() && !keyPwd.isNullOrBlank()) {
                storeFile = keystoreFile
                storePassword = storePwd
                keyAlias = keyAliasVal
                keyPassword = keyPwd
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val releaseSign = signingConfigs.getByName("release")
            if (releaseSign.storeFile != null) {
                signingConfig = releaseSign
            }
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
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
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.webkit:webkit:1.12.1")
}
