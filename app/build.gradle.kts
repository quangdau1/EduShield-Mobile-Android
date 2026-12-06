plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "vn.edushield.mobile"
    compileSdk = 34

    defaultConfig {
        applicationId = "vn.edushield.mobile"
        minSdk = 26
        targetSdk = 34
        versionCode = 3
        versionName = "1.2-android"
    }

    flavorDimensions += "mode"
    productFlavors {
        create("shared") {
            dimension = "mode"
            versionName = "1.2-shared"
            buildConfigField("boolean", "USE_ACCESSIBILITY_GUARD", "false")
        }
        create("dedicated") {
            dimension = "mode"
            versionName = "1.2-android"
            buildConfigField("boolean", "USE_ACCESSIBILITY_GUARD", "true")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.biometric:biometric:1.1.0")
}
