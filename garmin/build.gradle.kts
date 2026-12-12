import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The full build's bridge to Garmin watches (glucowatch D17): the gluco-garmin watch app, over Garmin's Connect IQ
// Mobile SDK, which is closed and so lives only here. Built inside glucowatch's build as :extra-garmin, on
// glucowatch's :extras-api seams, never on the app.
plugins {
    id("com.android.library")
}

android {
    namespace = "io.github.antonkulaga.glucowatch.extra.garmin"
    compileSdk = 36
    defaultConfig {
        minSdk = 29
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(21)
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":extras-api"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    // Garmin's Connect IQ Mobile SDK, from Maven Central. Closed: never in the F-Droid build.
    implementation("com.garmin.connectiq:ciq-companion-app-sdk:2.4.0@aar")
}
