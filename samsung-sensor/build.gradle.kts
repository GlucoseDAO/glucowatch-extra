import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The full watch app's night recorder (glucowatch D43): beat-to-beat intervals from Samsung's Health Sensor SDK on a
// Galaxy watch. Built inside glucowatch's build as :extra-samsung-sensor, on glucowatch's :extras-api seams.
//
// Samsung's SDK is not on any Maven repository and its licence does not let us redistribute it: it is never committed
// here. glucowatch's settings look for the owner's copy of samsung-health-sensor-api-1.4.1.aar in, in order, the Gradle
// property samsungSensorAar, the environment variable SAMSUNG_SENSOR_AAR, or this module's gitignored libs/ folder,
// include this module only when they find it, and hand the path on; without it the full build has no night beats.
plugins {
    id("com.android.library")
}

val sdkName = "samsung-health-sensor-api-1.4.1.aar"
val found = gradle.extensions.extraProperties.let { if (it.has("samsungSensorAar")) it.get("samsungSensorAar") as String else null }
val sdk: File = (found ?: providers.gradleProperty("samsungSensorAar").orNull ?: System.getenv("SAMSUNG_SENSOR_AAR"))
    ?.takeIf { it.isNotBlank() }?.let(::file) ?: file("libs/$sdkName")
if (!sdk.isFile) throw GradleException(
    "The full watch app needs Samsung's Health Sensor SDK, which is not in this repository: put $sdkName in " +
        "${file("libs")} or give its path with -PsamsungSensorAar=PATH or SAMSUNG_SENSOR_AAR=PATH (glucowatch-extra README)")

android {
    namespace = "io.github.antonkulaga.glucowatch.extra.samsungsensor"
    compileSdk = 36
    defaultConfig {
        minSdk = 33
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
    // AGP refuses a local .aar in a library ("Direct local .aar file dependencies are not supported when building an
    // AAR"). The SDK's AAR holds no resources and no native code, only classes.jar, a manifest whose two <queries>
    // this module's manifest repeats, and keep rules that consumer-rules.pro covers: its classes.jar is the whole SDK.
    implementation(files(zipTree(sdk).matching { include("classes.jar") }))
}
