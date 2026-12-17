import java.util.Properties

plugins {
    id("com.android.application")
}

// Google Play: upload key from keystore.properties (never committed), see GOOGLE_PLAY.md.
val playKeys = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

android {
    namespace = "cz.petr.bezpecnevideo"
    compileSdk = 36

    defaultConfig {
        // A separate app from the GitHub versions (cz.petr.bezpecnevideo, .dev): all can live on one TV.
        applicationId = "cz.petr.bezpecnevideo.play"
        minSdk = 26
        targetSdk = 36
        // Raise both for every upload to Google Play.
        versionCode = 1
        versionName = "1.0.0"
        buildConfigField("int", "LAN_PORT", "32797")
    }

    buildFeatures {
        buildConfig = true
        resValues = true
    }

    signingConfigs {
        create("play") {
            if (playKeys.isNotEmpty()) {
                storeFile = rootProject.file(playKeys.getProperty("storeFile"))
                storePassword = playKeys.getProperty("storePassword")
                keyAlias = playKeys.getProperty("keyAlias")
                keyPassword = playKeys.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (playKeys.isNotEmpty()) signingConfig = signingConfigs.getByName("play")
        }
    }
    // Tests check the Czech texts, whatever the language of the computer running them.
    testOptions {
        unitTests.all {
            it.systemProperty("user.language", "cs")
            it.systemProperty("user.country", "CZ")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
}

dependencies {
    implementation(project(":youtube-official"))
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
