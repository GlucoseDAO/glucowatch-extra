import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The full build's updater (glucowatch D17). Built only inside glucowatch's own build, which includes this project
// as :extra-updater; it depends on glucowatch's :extras-api seams and never on the app.
plugins {
    id("com.android.library")
}

android {
    namespace = "io.github.antonkulaga.glucowatch.extra.updater"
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
    // Install on watch: the copied ADB client (third_party/README.md) needs these, all from Maven Central or Google.
    implementation("androidx.annotation:annotation:1.9.1")
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    // TLS 1.3 with keying-material export for ADB pairing, without the platform's hidden API.
    implementation("org.conscrypt:conscrypt-android:2.10.0")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.2.21")
}
