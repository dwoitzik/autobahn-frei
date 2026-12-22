plugins { id("org.jetbrains.kotlin.jvm") }

kotlin { jvmToolchain(17) }

dependencies {
    compileOnly("org.json:json:20240303") // part of Android at runtime
    testImplementation("org.json:json:20240303")
    testImplementation(kotlin("test-junit"))
}

tasks.test {
    maxParallelForks = 4
    maxHeapSize = "1g"
    testLogging { events("failed"); showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
