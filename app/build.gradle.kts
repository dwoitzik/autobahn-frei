import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release builds are signed with a key kept outside the repository; without it they stay unsigned.
val signing = file(System.getProperty("user.home") + "/.config/autobahn-frei/signing.properties")

android {
    if (signing.exists()) {
        val p = Properties().apply { signing.inputStream().use(::load) }
        signingConfigs.create("release") {
            storeFile = file(p.getProperty("store"))
            storePassword = p.getProperty("password")
            keyAlias = "app"
            keyPassword = p.getProperty("password")
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("release")
    }
    namespace = "de.woitzik.autobahnfrei"
    compileSdk = 36
    defaultConfig {
        applicationId = "de.woitzik.autobahnfrei"
        minSdk = 29
        targetSdk = 36
        versionCode = 7
        versionName = "1.1.0"
        // Address of roads.bin written by .github/workflows/data.yml. Empty: only the bundled data is used.
        buildConfigField("String", "DATA_URL", "\"${providers.gradleProperty("dataUrl").getOrElse("")}\"")
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    androidResources { noCompress += "ogg" }
    lint { abortOnError = true }
}

kotlin { jvmToolchain(17) }

dependencies { implementation(project(":core")) }
