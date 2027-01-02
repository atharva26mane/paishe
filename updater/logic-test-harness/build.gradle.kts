/*
 * The same source files as the app (no copies): the logic package, the e2e-only folder source, and their tests.
 * Run: gradle -p updater/logic-test-harness test
 */
plugins {
    kotlin("jvm") version "2.0.21"
}

// Byte code for Java 17 like the Android app, built with whatever JDK runs Gradle (no toolchain download).
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

sourceSets {
    main {
        kotlin.srcDirs(
            "../app/src/main/java/com/paishe/updater/logic",
            "../app/src/e2e/java/com/paishe/updater/e2e",
        )
    }
    test {
        kotlin.srcDirs(
            "../app/src/test/java/com/paishe/updater/logic",
            "../app/src/testE2e/java/com/paishe/updater/logic",
            // Network tests use the JDK's own little HTTP server, which Android's class path doesn't have,
            // so they live only here and not in the app's src/test.
            "src/jvmTest",
        )
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
