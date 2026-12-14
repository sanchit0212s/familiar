plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.familiar.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.familiar.app"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0.1.${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}"
        // The bridge address baked into this build, so the owner never has to type one.
        // Empty when the build was made without FAMILIAR_RELAY; the app then asks for it.
        buildConfigField("String", "DEFAULT_RELAY", "\"${System.getenv("FAMILIAR_RELAY") ?: ""}\"")
    }

    // Release builds are signed with the key named by FAMILIAR_KEYSTORE (CI restores it from a
    // repository secret), so updates install over earlier versions. Without it, the debug key is used.
    val keystore = System.getenv("FAMILIAR_KEYSTORE")?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (keystore != null) {
            create("release") {
                storeFile = keystore
                storePassword = System.getenv("FAMILIAR_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("FAMILIAR_KEY_ALIAS") ?: "familiar"
                keyPassword = System.getenv("FAMILIAR_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        getByName("release") {
            // Not shrunk, so the released app is byte-for-byte the code the emulator tests ran.
            isMinifyEnabled = false
            signingConfig = if (keystore != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    packaging {
        resources.excludes += setOf("META-INF/*.kotlin_module", "META-INF/versions/**", "META-INF/{AL2.0,LGPL2.1}")
    }
}

dependencies {
    implementation(project(":core"))

    // The interface: Jetpack Compose with Material 3.
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
}
