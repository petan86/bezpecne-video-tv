plugins {
    id("com.android.application")
}

// Raise for every DEV build published as a GitHub pre-release (tag v<versionName>-dev.<devBuild>).
val devBuild = 2

android {
    namespace = "cz.petr.bezpecnevideo"
    compileSdk = 36

    defaultConfig {
        applicationId = "cz.petr.bezpecnevideo"
        minSdk = 26
        targetSdk = 36
        versionCode = 44
        versionName = "0.5.0"
    }

    buildFeatures {
        buildConfig = true
        resValues = true
    }

    // "stable" is the app from main (same package as all earlier versions); "dev" is the develop
    // build. They are separate apps, so both can be installed on one TV side by side.
    flavorDimensions += "channel"
    productFlavors {
        create("stable") {
            dimension = "channel"
            resValue("string", "app_name", "Bezpečné video")
            buildConfigField("String", "UPDATE_CHANNEL", "\"stable\"")
            buildConfigField("int", "LAN_PORT", "32795")
        }
        create("dev") {
            dimension = "channel"
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-dev.$devBuild"
            versionCode = 42 * 100 + devBuild
            resValue("string", "app_name", "Bezpečné video DEV")
            buildConfigField("String", "UPDATE_CHANNEL", "\"dev\"")
            buildConfigField("int", "LAN_PORT", "32796")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
