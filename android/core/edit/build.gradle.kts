plugins {
    kotlin("jvm")
    `java-library`
}

// The editor's pure half: every op, undo, and the drag-sync automaton. No
// Android in here on purpose -- it is goldened against the desktop the same
// way core/document is, and that only works where a plain JVM can run it.
kotlin { jvmToolchain(21) }

dependencies {
    api(project(":core:document"))
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    testLogging { showStandardStreams = true }
}
