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
}
