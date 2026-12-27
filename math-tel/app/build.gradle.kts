import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Optional release signing: if a keystore.properties exists in the project
// root (see keystore.properties.example), the release build is signed with
// YOUR keystore. Without it, assembleRelease produces an unsigned APK and
// assembleDebug produces a debug-signed APK. Never commit a real keystore
// or keystore.properties (both are git-ignored).
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.telgame.mathbattle"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.telgame.mathbattle"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0-trial"
    }

    signingConfigs {
        create("release") {
            if (keystorePropertiesFile.exists()) {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            if (keystorePropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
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
    // No AndroidX, no ML Kit, no third-party code at all: the app is
    // built ONLY on the Android framework API. This keeps the APK in
    // the kilobyte range (framework-only classes.dex).
    testImplementation("junit:junit:4.13.2")
}
