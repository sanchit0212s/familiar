// Compiles the Android app's sources against a published copy of the Android
// framework, so they can be type-checked without the Android SDK. Not shipped.
plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
    sourceSets["main"].kotlin.srcDir("../app/src/main/kotlin")
    // The Compose interface needs androidx, which only the real Android build has.
    sourceSets["main"].kotlin.exclude("**/ui/**")
    sourceSets["main"].kotlin.exclude("**/MainActivity.kt")
}

dependencies {
    implementation(project(":core"))
    compileOnly("org.robolectric:android-all:15-robolectric-12650502")
}
