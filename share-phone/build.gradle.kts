plugins {
    id("com.android.application")
}

// Phone companion: appears in the Share menu of the YouTube app and sends the link to the TV.
android {
    namespace = "cz.petr.bezpecnevideo.share"
    compileSdk = 36

    defaultConfig {
        applicationId = "cz.petr.bezpecnevideo.share"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
