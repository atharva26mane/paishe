// Runs the Updater's pure-Kotlin logic tests on a plain JVM, without the Android SDK.
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}
dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}
rootProject.name = "updater-logic-test-harness"
