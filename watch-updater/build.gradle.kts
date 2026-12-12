import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The full watch app's updater (glucowatch D17): installs the watch packages the paired phone offers. Built inside
// glucowatch's build as :extra-watch-updater, on glucowatch's :extras-api seams, never on the app.
plugins {
    id("com.android.library")
}

android {
    namespace = "io.github.antonkulaga.glucowatch.extra.watchupdater"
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
}
