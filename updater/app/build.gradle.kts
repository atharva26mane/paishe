import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

/** The Updater's own version, kept in one small file that CI also reads for the release file name. */
val updaterVersion = Properties().apply { rootProject.file("version.properties").inputStream().use { load(it) } }

android {
    namespace = "com.paishe.updater"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.paishe.updater"
        minSdk = 26
        targetSdk = 35
        // -PupdaterVersionCode=N only for the emulator test of "the Updater updates itself" (a second e2e build).
        versionCode = (findProperty("updaterVersionCode") as String?)?.toInt() ?: updaterVersion.getProperty("versionCode").trim().toInt()
        versionName = updaterVersion.getProperty("versionName").trim()
        buildConfigField("boolean", "E2E", "false")
    }

    /*
     * Signing: none here on purpose. CI signs the unsigned APK with apksigner and his private key (from GitHub
     * Secrets) and checks the key fingerprint before releasing. There is no debug-key fallback for release.
     */
    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = null
            buildConfigField("boolean", "E2E", "false")
        }
        // For emulator tests only: reads the feed and APKs from files/e2e-feed/ (src/e2e). Never released.
        create("e2e") {
            initWith(getByName("release"))
            isDebuggable = true
            signingConfig = null
            buildConfigField("boolean", "E2E", "true")
            matchingFallbacks += listOf("release")
        }
    }

    sourceSets {
        // Real builds get the network source; the e2e build type gets src/e2e (its default folder) instead.
        getByName("release").java.srcDir("src/network/java")
        getByName("debug").java.srcDir("src/network/java")
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    testOptions {
        unitTests.all {
            it.testLogging { events("passed", "failed", "skipped") }
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
