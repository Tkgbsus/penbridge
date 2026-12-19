plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.penbridge.tablet"
    compileSdk = 35

    buildFeatures { buildConfig = true }

    // Both sides of the protocol test against the same bytes. Only unit tests
    // see these files, so they are excluded from the APK.
    sourceSets.getByName("test").resources.srcDir(rootProject.file("../server/protocol/testdata"))

    defaultConfig {
        applicationId = "com.penbridge.tablet"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
    }

    signingConfigs {
        // Optional release signing via environment variables (see README).
        create("release") {
            val ks = System.getenv("PENBRIDGE_KEYSTORE")
            if (ks != null) {
                storeFile = file(ks)
                storePassword = System.getenv("PENBRIDGE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("PENBRIDGE_KEY_ALIAS")
                keyPassword = System.getenv("PENBRIDGE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (System.getenv("PENBRIDGE_KEYSTORE") != null)
                signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}

// A change to the Go server must invalidate the cached integration test.
tasks.withType<Test>().configureEach {
    testLogging { events("passed", "skipped", "failed") }
    providers.environmentVariable("PENBRIDGE_SERVER_BIN").orNull?.let { server ->
        inputs.file(server).withPropertyName("penBridgeServer")
        environment("PENBRIDGE_SERVER_BIN", server)
    }
}
