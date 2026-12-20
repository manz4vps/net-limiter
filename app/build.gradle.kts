plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Diisi oleh GitHub Actions (-P...). Default dipakai kalau build lokal.
val appVersionName = (findProperty("appVersionName") as String?) ?: "1.0"
val appVersionCode = (findProperty("appVersionCode") as String?)?.toIntOrNull() ?: 1
val githubRepo = (findProperty("githubRepo") as String?) ?: "USERNAME/NetLimiter"

android {
    namespace = "com.netlimiter.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.netlimiter.app"
        minSdk = 24
        targetSdk = 33
        versionCode = appVersionCode
        versionName = appVersionName
        buildConfigField("String", "GITHUB_REPO", "\"$githubRepo\"")
    }

    buildFeatures {
        buildConfig = true
    }

    val ksFile: String? = System.getenv("KEYSTORE_FILE")
    signingConfigs {
        if (ksFile != null) {
            create("release") {
                storeFile = file(ksFile)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Tanpa keystore (build lokal) -> pakai debug key supaya tetap bisa diinstall.
            signingConfig = if (ksFile != null) signingConfigs.getByName("release")
            else signingConfigs.getByName("debug")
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
    implementation("androidx.core:core:1.12.0") // FileProvider untuk install update
}
